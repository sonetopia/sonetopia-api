package com.sonetopia.service;

import com.sonetopia.model.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.entity.User;
import com.sonetopia.model.AuthResponse;
import com.sonetopia.model.AppleLoginRequest;
import com.sonetopia.model.ForgotPasswordRequest;
import com.sonetopia.model.ResetPasswordRequest;
import com.sonetopia.model.GithubLoginRequest;
import com.sonetopia.model.GoogleLoginRequest;
import com.sonetopia.model.LoginRequest;
import com.sonetopia.model.RegisterRequest;
import com.sonetopia.model.ResendVerificationRequest;
import com.sonetopia.repository.UserRepository;
import com.sonetopia.security.JwtService;

@Service
public class AuthService {

  private static final Logger logger = LoggerFactory.getLogger(AuthService.class);

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private PasswordEncoder passwordEncoder;

  @Autowired
  private JwtService jwtService;

  @Autowired
  private ValidationService validationService;

  @Autowired
  private UserService userService;

  @Autowired
  private EmailService emailService;

  @Autowired
  @Qualifier("googleJwtDecoder")
  private JwtDecoder googleJwtDecoder;

  @Autowired
  private GithubOAuthClient githubOAuthClient;

  @Autowired
  private AppleTokenVerifier appleTokenVerifier;

  @Autowired
  private RefreshTokenService refreshTokenService;

  @Value("${app.email.verification-resend-cooldown-seconds:60}")
  private long verificationResendCooldownSeconds;

  @Autowired
  private UserCapacityService capacityService;

  @Transactional(noRollbackFor = WaitlistedException.class)
  public AuthResponse register(RegisterRequest request) {
    validationService.validate(request);

    if (userRepository.findByUsername(request.getUsername()).isPresent()) {
      throw new ApiException(ErrorCode.USERNAME_TAKEN, HttpStatus.CONFLICT, "Username already exists");
    }

    if (userRepository.findByEmail(request.getEmail()).isPresent()) {
      throw new ApiException(ErrorCode.EMAIL_TAKEN, HttpStatus.CONFLICT, "Email already exists");
    }

    // No seat, or only as many as people are waiting for: the account is kept as a waiting list entry, without a verification email.
    boolean seat = capacityService.hasFreeSeat();

    LocalDateTime now = LocalDateTime.now();

    User user = new User();
    user.setUsername(request.getUsername());
    user.setName(request.getName());
    user.setEmail(request.getEmail());
    user.setPassword(passwordEncoder.encode(request.getPassword()));
    user.setStorageUsed(0L);
    user.setIsAdmin(false);
    user.setEmailVerificationSentAt(seat ? now : null);
    user.setCreatedAt(now);
    user.setUpdatedAt(now);

    userRepository.save(user);

    if (!seat) {
      throw new WaitlistedException();
    }

    try {
      emailService.sendVerificationEmail(user, jwtService.generateEmailVerificationToken(user));
    } catch (MailException exception) {
      logger.error("Failed to send verification email to {}", user.getEmail(), exception);
      throw new ApiException(
        ErrorCode.EMAIL_SEND_FAILED,
        HttpStatus.BAD_GATEWAY,
        "Failed to send verification email",
        exception
      );
    }

    return buildAuthResponse(user);
  }

  @Transactional(noRollbackFor = WaitlistedException.class)
  public void verifyEmail(String token) {
    UUID userId;
    try {
      userId = jwtService.extractEmailVerificationUserId(token);
    } catch (RuntimeException exception) {
      throw new ApiException(
        ErrorCode.INVALID_VERIFICATION_TOKEN,
        HttpStatus.BAD_REQUEST,
        "Invalid or expired verification token",
        exception
      );
    }

    User user = userRepository.findById(userId)
        .orElseThrow(() -> new ApiException(
          ErrorCode.INVALID_VERIFICATION_TOKEN,
          HttpStatus.BAD_REQUEST,
          "Invalid or expired verification token"
        ));

    if (user.getEmailVerifiedAt() == null) {
      if (!capacityService.canVerify()) {
        // The seat was taken while the email sat unopened: back to the waiting list.
        user.setEmailVerificationSentAt(null);
        userRepository.save(user);
        throw new WaitlistedException();
      }
      LocalDateTime now = LocalDateTime.now();
      user.setEmailVerifiedAt(now);
      user.setUpdatedAt(now);
      userRepository.save(user);
    }
  }

  public void resendVerificationEmail(ResendVerificationRequest request) {
    validationService.validate(request);

    User user = userRepository.findByEmail(request.getEmail()).orElse(null);
    if (user == null || user.getEmailVerifiedAt() != null) {
      return;
    }

    // The waiting list is first come, first served: the invitation email comes from the admin command.
    if (UserCapacityService.isWaitlisted(user)) {
      return;
    }

    if (!capacityService.holdsReservation(user) && !capacityService.hasFreeSeat()) {
      user.setEmailVerificationSentAt(null);
      userRepository.save(user);
      throw new WaitlistedException();
    }

    LocalDateTime now = LocalDateTime.now();
    LocalDateTime sentAt = user.getEmailVerificationSentAt();
    if (sentAt != null) {
      long elapsedSeconds = Duration.between(sentAt, now).getSeconds();
      if (elapsedSeconds < verificationResendCooldownSeconds) {
        long waitSeconds = verificationResendCooldownSeconds - Math.max(elapsedSeconds, 0);
        throw new ApiException(
          ErrorCode.EMAIL_COOLDOWN,
          HttpStatus.TOO_MANY_REQUESTS,
          "Please wait " + waitSeconds + " seconds before requesting another verification email"
        );
      }
    }

    try {
      emailService.sendVerificationEmail(user, jwtService.generateEmailVerificationToken(user));
    } catch (MailException exception) {
      logger.error("Failed to resend verification email to {}", user.getEmail(), exception);
      throw new ApiException(
        ErrorCode.EMAIL_SEND_FAILED,
        HttpStatus.BAD_GATEWAY,
        "Failed to send verification email",
        exception
      );
    }

    user.setEmailVerificationSentAt(now);
    user.setUpdatedAt(now);
    userRepository.save(user);
  }

  private final Map<String, Instant> passwordResetRequests = new ConcurrentHashMap<>();

  /**
   * Always answers the same way, whether or not the email has an account. The cooldown applies to
   * every address for the same reason.
   */
  public void requestPasswordReset(ForgotPasswordRequest request) {
    validationService.validate(request);

    String email = request.getEmail().trim().toLowerCase(Locale.ROOT);
    Instant now = Instant.now();

    if (passwordResetRequests.size() > 10_000) {
      passwordResetRequests.values().removeIf(sentAt -> sentAt.plusSeconds(verificationResendCooldownSeconds).isBefore(now));
    }
    Instant previous = passwordResetRequests.get(email);
    if (previous != null) {
      long waitSeconds = verificationResendCooldownSeconds - Duration.between(previous, now).getSeconds();
      if (waitSeconds > 0) {
        throw new ApiException(
          ErrorCode.EMAIL_COOLDOWN,
          HttpStatus.TOO_MANY_REQUESTS,
          "Please wait " + waitSeconds + " seconds before requesting another reset email"
        );
      }
    }
    passwordResetRequests.put(email, now);

    User user = userRepository.findByEmailIgnoreCase(email).orElse(null);
    if (user == null) {
      return;
    }

    try {
      emailService.sendPasswordResetEmail(user, jwtService.generatePasswordResetToken(user));
    } catch (MailException exception) {
      logger.error("Failed to send password reset email to {}", user.getEmail(), exception);
      throw new ApiException(
        ErrorCode.EMAIL_SEND_FAILED,
        HttpStatus.BAD_GATEWAY,
        "Failed to send password reset email",
        exception
      );
    }
  }

  @Transactional
  public void resetPassword(ResetPasswordRequest request) {
    validationService.validate(request);

    ResponseStatusException invalid = new ApiException(
      ErrorCode.INVALID_RESET_LINK,
      HttpStatus.BAD_REQUEST,
      "Invalid or expired reset link"
    );

    JwtService.PasswordResetClaims claims;
    try {
      claims = jwtService.extractPasswordResetClaims(request.getToken());
    } catch (RuntimeException exception) {
      throw invalid;
    }

    User user = userRepository.findById(claims.userId()).orElseThrow(() -> invalid);
    boolean unchanged = MessageDigest.isEqual(
      JwtService.passwordFingerprint(user).getBytes(StandardCharsets.UTF_8),
      claims.passwordFingerprint().getBytes(StandardCharsets.UTF_8)
    );
    if (!unchanged) {
      throw invalid;
    }

    LocalDateTime now = LocalDateTime.now();
    user.setPassword(passwordEncoder.encode(request.getPassword()));
    // Opening the link proves the mailbox is theirs.
    if (user.getEmailVerifiedAt() == null) {
      user.setEmailVerifiedAt(now);
    }
    user.setUpdatedAt(now);
    // Flush first: revokeAll is a bulk update that clears the persistence context, which would
    // silently throw away the pending password change.
    userRepository.saveAndFlush(user);

    refreshTokenService.revokeAll(user.getId());
  }

  @Transactional
  public AuthResponse login(LoginRequest request) {
    validationService.validate(request);

    String identifier = request.getUsername().trim();
    User user = userRepository.findByUsername(identifier)
        .or(() -> userRepository.findByEmailIgnoreCase(identifier))
        .orElseThrow(() -> new ApiException(
          ErrorCode.INVALID_CREDENTIALS,
          HttpStatus.UNAUTHORIZED,
          "Invalid username/email or password"
        ));

    if (user.getPassword() == null
        || !passwordEncoder.matches(request.getPassword(), user.getPassword())) {
      throw new ApiException(
        ErrorCode.INVALID_CREDENTIALS,
        HttpStatus.UNAUTHORIZED,
        "Invalid username/email or password"
      );
    }

    if (UserCapacityService.isWaitlisted(user)) {
      throw new WaitlistedException();
    }

    return buildAuthResponse(user);
  }

  @Transactional(noRollbackFor = WaitlistedException.class)
  public AuthResponse loginWithGoogle(GoogleLoginRequest request) {
    validationService.validate(request);

    Jwt googleToken;
    try {
      googleToken = googleJwtDecoder.decode(request.getIdToken());
    } catch (JwtException exception) {
      throw new ApiException(ErrorCode.OAUTH_FAILED, HttpStatus.UNAUTHORIZED, "Invalid Google token", exception);
    }

    String googleId = googleToken.getSubject();
    String email = googleToken.getClaimAsString("email");
    Boolean emailVerified = googleToken.getClaim("email_verified");

    if (googleId == null || googleId.isBlank()
        || email == null || email.isBlank()
        || !Boolean.TRUE.equals(emailVerified)) {
      throw new ApiException(
        ErrorCode.OAUTH_EMAIL_NOT_VERIFIED,
        HttpStatus.UNAUTHORIZED,
        "Google account email is not verified"
      );
    }

    return loginWithOAuthUser(
      OAuthProvider.GOOGLE,
      googleId,
      email,
      googleToken.getClaimAsString("name")
    );
  }

  @Transactional(noRollbackFor = WaitlistedException.class)
  public AuthResponse loginWithGithub(GithubLoginRequest request) {
    validationService.validate(request);

    GithubOAuthClient.GithubUser githubUser = githubOAuthClient.fetchUser(request.getCode());

    return loginWithOAuthUser(
      OAuthProvider.GITHUB,
      githubUser.id(),
      githubUser.email(),
      githubUser.name()
    );
  }

  @Transactional(noRollbackFor = WaitlistedException.class)
  public AuthResponse loginWithApple(AppleLoginRequest request) {
    validationService.validate(request);

    AppleTokenVerifier.AppleIdentity identity = appleTokenVerifier.verify(request.getIdToken());
    User existingUser = userRepository.findByAppleId(identity.subject()).orElse(null);

    if (existingUser == null
        && (!identity.emailVerified()
          || identity.email() == null
          || identity.email().isBlank())) {
      throw new ApiException(
        ErrorCode.OAUTH_EMAIL_NOT_VERIFIED,
        HttpStatus.UNAUTHORIZED,
        "Apple account email is not verified"
      );
    }

    return loginWithOAuthUser(
      OAuthProvider.APPLE,
      identity.subject(),
      identity.email(),
      request.getName()
    );
  }

  public AuthResponse refresh(String refreshToken) {
    RefreshTokenService.RotatedToken rotatedToken = refreshTokenService.rotate(refreshToken);
    return buildAuthResponse(rotatedToken.user(), rotatedToken.refreshToken());
  }

  public void logout(String refreshToken) {
    refreshTokenService.revoke(refreshToken);
  }

  private AuthResponse loginWithOAuthUser(
      OAuthProvider provider,
      String providerId,
      String email,
      String name
  ) {
    LocalDateTime now = LocalDateTime.now();
    User user = findUserByProviderId(provider, providerId);
    boolean created = false;
    boolean linked = false;

    if (user == null) {
      linked = true;
      if (email == null || email.isBlank()) {
        throw new ApiException(
          ErrorCode.OAUTH_EMAIL_NOT_AVAILABLE,
          HttpStatus.UNAUTHORIZED,
          provider.displayName + " account email is not available"
        );
      }

      user = userRepository.findByEmail(email).orElse(null);

      if (user == null) {
        created = true;
        user = new User();
        user.setUsername(generateUsername(email));
        user.setName(resolveName(name, email));
        user.setEmail(email);
        user.setStorageUsed(0L);
        user.setIsAdmin(false);
        user.setCreatedAt(now);
      } else if (getProviderId(provider, user) != null) {
        throw new ApiException(
          ErrorCode.OAUTH_ACCOUNT_CONFLICT,
          HttpStatus.CONFLICT,
          "Email is already linked to another " + provider.displayName + " account"
        );
      }

      setProviderId(provider, user, providerId);
    }

    // Signing in with a provider proves the email, but a seat is still needed to be verified.
    if (user.getEmailVerifiedAt() == null) {
      boolean verifyNow;
      if (created) {
        verifyNow = capacityService.hasFreeSeat();
      } else if (UserCapacityService.isWaitlisted(user)) {
        verifyNow = false;
      } else {
        verifyNow = capacityService.canVerify();
      }

      user.setUpdatedAt(now);
      if (verifyNow) {
        user.setEmailVerifiedAt(now);
      } else {
        user.setEmailVerificationSentAt(null);
      }
      userRepository.save(user);

      if (!verifyNow) {
        throw new WaitlistedException();
      }
    } else if (linked) {
      user.setUpdatedAt(now);
      userRepository.save(user);
    }

    return buildAuthResponse(user);
  }

  private User findUserByProviderId(OAuthProvider provider, String providerId) {
    return switch (provider) {
      case GOOGLE -> userRepository.findByGoogleId(providerId).orElse(null);
      case GITHUB -> userRepository.findByGithubId(providerId).orElse(null);
      case APPLE -> userRepository.findByAppleId(providerId).orElse(null);
    };
  }

  private String getProviderId(OAuthProvider provider, User user) {
    return switch (provider) {
      case GOOGLE -> user.getGoogleId();
      case GITHUB -> user.getGithubId();
      case APPLE -> user.getAppleId();
    };
  }

  private void setProviderId(OAuthProvider provider, User user, String providerId) {
    switch (provider) {
      case GOOGLE -> user.setGoogleId(providerId);
      case GITHUB -> user.setGithubId(providerId);
      case APPLE -> user.setAppleId(providerId);
    }
  }

  private String generateUsername(String email) {
    int at = email.indexOf('@');
    String localPart = at > 0 ? email.substring(0, at) : email;
    String base = localPart.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");

    if (base.length() < 3) {
      base = "user" + base;
    }
    base = base.substring(0, Math.min(base.length(), 40));

    String candidate = base;
    int suffix = 1;
    while (userRepository.findByUsername(candidate).isPresent()) {
      String suffixText = String.valueOf(suffix++);
      candidate = base.substring(0, Math.min(base.length(), 50 - suffixText.length())) + suffixText;
    }
    return candidate;
  }

  private String resolveName(String name, String email) {
    if (name == null || name.isBlank()) {
      int at = email.indexOf('@');
      name = at > 0 ? email.substring(0, at) : email;
    }
    return name.length() > 100 ? name.substring(0, 100) : name;
  }

  private AuthResponse buildAuthResponse(User user) {
    return buildAuthResponse(user, refreshTokenService.issue(user));
  }

  private AuthResponse buildAuthResponse(
      User user,
      RefreshTokenService.IssuedToken refreshToken
  ) {
    return AuthResponse.builder()
        .token(jwtService.generateToken(user))
        .tokenType("Bearer")
        .expiresIn(jwtService.getExpirationSeconds())
        .refreshToken(refreshToken.token())
        .refreshTokenExpiresIn(refreshToken.expiresInSeconds())
        .user(userService.toUserResponse(user))
        .build();
  }

  private enum OAuthProvider {
    GOOGLE("Google"),
    GITHUB("GitHub"),
    APPLE("Apple");

    private final String displayName;

    OAuthProvider(String displayName) {
      this.displayName = displayName;
    }
  }
}
