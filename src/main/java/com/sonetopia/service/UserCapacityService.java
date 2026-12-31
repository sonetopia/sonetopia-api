package com.sonetopia.service;

import java.time.LocalDateTime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.sonetopia.entity.User;
import com.sonetopia.model.SeatsResponse;
import com.sonetopia.repository.UserRepository;

/**
 * Seats for registered users ({@code MAX_USERS}).
 *
 * <ul>
 *   <li>A seat is taken by a <b>verified</b> user, so abandoned sign-ups cost nothing.</li>
 *   <li>A verification email that is still valid <b>reserves</b> a seat for its recipient.</li>
 *   <li>An unverified user who never got an email (because there was no seat) is on the
 *       <b>waiting list</b>: {@code email_verification_sent_at} is null.</li>
 * </ul>
 */
@Service
public class UserCapacityService {

  private final UserRepository userRepository;
  private final long maxUsers;
  private final long reservationMillis;

  public UserCapacityService(
      UserRepository userRepository,
      @Value("${app.auth.max-users:150}") long maxUsers,
      @Value("${spring.security.email-verification.expiration:86400000}") long reservationMillis) {
    this.userRepository = userRepository;
    this.maxUsers = maxUsers;
    this.reservationMillis = reservationMillis;
  }

  public boolean isCapped() {
    return maxUsers > 0;
  }

  public long maxUsers() {
    return maxUsers;
  }

  public static boolean isWaitlisted(User user) {
    return user.getEmailVerifiedAt() == null && user.getEmailVerificationSentAt() == null;
  }

  /** True while the verification email this user holds can still be used. */
  public boolean holdsReservation(User user) {
    return user.getEmailVerifiedAt() == null
        && user.getEmailVerificationSentAt() != null
        && user.getEmailVerificationSentAt().isAfter(reservationCutoff());
  }

  /** Seats nobody has, counting unexpired verification emails as taken. */
  public long freeSeats() {
    if (!isCapped()) {
      return Long.MAX_VALUE;
    }
    long taken = userRepository.countByEmailVerifiedAtIsNotNull()
        + userRepository.countByEmailVerifiedAtIsNullAndEmailVerificationSentAtAfter(reservationCutoff());
    return Math.max(0L, maxUsers - taken);
  }

  public SeatsResponse seats() {
    return new SeatsResponse(
      userRepository.countByEmailVerifiedAtIsNotNull(),
      isCapped() ? maxUsers : null,
      isCapped() ? freeSeats() : null,
      waiting()
    );
  }

  /** A seat for someone who is not on the waiting list: one that is left after everybody on it. */
  public boolean hasFreeSeat() {
    return freeSeats() > waiting();
  }

  private long waiting() {
    return userRepository.countByEmailVerifiedAtIsNullAndEmailVerificationSentAtIsNull();
  }

  /** Last check when someone actually verifies: the verified count alone decides. */
  public boolean canVerify() {
    return !isCapped() || userRepository.countByEmailVerifiedAtIsNotNull() < maxUsers;
  }

  private LocalDateTime reservationCutoff() {
    return LocalDateTime.now().minusNanos(reservationMillis * 1_000_000L);
  }
}
