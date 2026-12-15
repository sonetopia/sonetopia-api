package com.sonetopia.command;

import java.time.LocalDateTime;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.mail.MailException;
import org.springframework.stereotype.Component;

import com.sonetopia.entity.User;
import com.sonetopia.repository.UserRepository;
import com.sonetopia.security.JwtService;
import com.sonetopia.service.EmailService;
import com.sonetopia.service.UserCapacityService;

/**
 * Emails the people on the waiting list, longest wait first, one per free seat. Run it after
 * raising {@code MAX_USERS} or after seats open up. Each email reserves a seat until it expires,
 * so running it twice never invites more people than there is room for.
 */
@Component
public class InviteWaitlistRunner implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(InviteWaitlistRunner.class);

  public static final String INVITE_OPTION = "invite-waitlist";
  public static final String LIMIT_OPTION = "limit";
  public static final String DRY_RUN_OPTION = "dry-run";

  private final UserRepository userRepository;
  private final UserCapacityService capacityService;
  private final EmailService emailService;
  private final JwtService jwtService;

  public InviteWaitlistRunner(
      UserRepository userRepository,
      UserCapacityService capacityService,
      EmailService emailService,
      JwtService jwtService
  ) {
    this.userRepository = userRepository;
    this.capacityService = capacityService;
    this.emailService = emailService;
    this.jwtService = jwtService;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!args.containsOption(INVITE_OPTION)) {
      return;
    }

    boolean dryRun = args.containsOption(DRY_RUN_OPTION);
    String prefix = dryRun ? "[dry run] " : "";

    List<User> waiting = userRepository.findByEmailVerifiedAtIsNullAndEmailVerificationSentAtIsNullOrderByCreatedAtAsc();
    long free = capacityService.freeSeats();
    long budget = Math.min(free, readLimit(args));

    System.out.println(prefix + waiting.size() + " on the waiting list, "
        + (capacityService.isCapped() ? free + " free seat(s)" : "no user limit") + ".");

    int invited = 0;
    int failed = 0;
    for (User user : waiting) {
      if (invited >= budget) {
        break;
      }
      String label = user.getUsername() + " <" + user.getEmail() + "> waiting since " + user.getCreatedAt();
      if (dryRun) {
        invited++;
        System.out.println("  would invite " + label);
        continue;
      }
      try {
        emailService.sendVerificationEmail(user, jwtService.generateEmailVerificationToken(user), true);
        user.setEmailVerificationSentAt(LocalDateTime.now());
        userRepository.save(user);
        invited++;
        System.out.println("  invited " + label);
      } catch (MailException exception) {
        failed++;
        log.error("Failed to invite {}", user.getEmail(), exception);
        System.out.println("  FAILED " + label + ": " + exception.getMessage());
      }
    }

    System.out.println(prefix + "Done. Invited " + invited + ", failed " + failed + ", still waiting "
        + (waiting.size() - invited) + ". You can stop the app with Ctrl+C.");
  }

  private long readLimit(ApplicationArguments args) {
    List<String> values = args.getOptionValues(LIMIT_OPTION);
    if (values == null || values.isEmpty()) {
      return Long.MAX_VALUE;
    }
    try {
      long limit = Long.parseLong(values.get(0).trim());
      if (limit < 0) {
        throw new NumberFormatException();
      }
      return limit;
    } catch (NumberFormatException exception) {
      throw new IllegalArgumentException("--" + LIMIT_OPTION + " must be a whole number, got '" + values.get(0) + "'");
    }
  }
}
