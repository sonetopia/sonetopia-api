package com.sonetopia.command;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import com.sonetopia.entity.User;
import com.sonetopia.repository.UserRepository;
import com.sonetopia.service.UserCapacityService;
import com.sonetopia.service.UserService;

/**
 * Deletes accounts whose verification email went unanswered. They no longer hold a seat (see
 * {@code MAX_USERS}), so this is housekeeping rather than a need. People on the waiting list never
 * got an email and are kept: they are waiting for a seat, not abandoning one.
 */
@Component
public class CleanupUnverifiedUsersRunner implements ApplicationRunner {

  public static final String CLEANUP_OPTION = "cleanup-unverified-users";
  public static final String OLDER_THAN_DAYS_OPTION = "older-than-days";
  public static final String DRY_RUN_OPTION = "dry-run";
  public static final int DEFAULT_OLDER_THAN_DAYS = 7;

  private final UserRepository userRepository;
  private final UserService userService;

  public CleanupUnverifiedUsersRunner(UserRepository userRepository, UserService userService) {
    this.userRepository = userRepository;
    this.userService = userService;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!args.containsOption(CLEANUP_OPTION)) {
      return;
    }

    boolean dryRun = args.containsOption(DRY_RUN_OPTION);
    int days = readDays(args);
    LocalDateTime cutoff = LocalDateTime.now().minusDays(days);

    List<User> candidates = userRepository.findByEmailVerifiedAtIsNullAndCreatedAtBefore(cutoff).stream()
        .filter(user -> !Boolean.TRUE.equals(user.getIsAdmin()))
        .filter(user -> !UserCapacityService.isWaitlisted(user))
        .toList();

    String prefix = dryRun ? "[dry run] " : "";
    System.out.println(prefix + "Found " + candidates.size() + " unverified user(s) registered more than " + days + " day(s) ago.");

    int deleted = 0;
    int failed = 0;
    for (User user : candidates) {
      String label = user.getUsername() + " <" + user.getEmail() + "> registered " + user.getCreatedAt();
      if (dryRun) {
        System.out.println("  would delete " + label);
        continue;
      }
      try {
        userService.delete(user);
        deleted++;
        System.out.println("  deleted " + label);
      } catch (RuntimeException exception) {
        failed++;
        System.out.println("  FAILED " + label + ": " + exception.getMessage());
      }
    }

    System.out.println(prefix + "Done. Deleted " + deleted + ", failed " + failed + ". You can stop the app with Ctrl+C.");
  }

  private int readDays(ApplicationArguments args) {
    List<String> values = args.getOptionValues(OLDER_THAN_DAYS_OPTION);
    if (values == null || values.isEmpty()) {
      return DEFAULT_OLDER_THAN_DAYS;
    }
    try {
      int days = Integer.parseInt(values.get(0).trim());
      if (days < 0) {
        throw new NumberFormatException();
      }
      return days;
    } catch (NumberFormatException exception) {
      throw new IllegalArgumentException("--" + OLDER_THAN_DAYS_OPTION + " must be a whole number of days, got '" + values.get(0) + "'");
    }
  }
}
