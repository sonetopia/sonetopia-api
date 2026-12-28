package com.sonetopia.service;

import java.time.Duration;
import java.time.Instant;

import org.springframework.stereotype.Component;

/** Set while YouTube refuses this server. Asking on would only make that last longer. */
@Component
public class YouTubePause {

  static final Duration LENGTH = Duration.ofMinutes(30);

  private volatile Instant until = Instant.EPOCH;

  void begin() {
    until = Instant.now().plus(LENGTH);
  }

  void end() {
    until = Instant.EPOCH;
  }

  public boolean isActive() {
    return Instant.now().isBefore(until);
  }
}
