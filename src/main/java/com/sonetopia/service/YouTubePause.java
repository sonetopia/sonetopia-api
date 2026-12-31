package com.sonetopia.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.sonetopia.model.SearchSource;

/** Set while YouTube refuses this server. Asking on would only make that last longer. */
@Component
public class YouTubePause {

  static final Duration LENGTH = Duration.ofMinutes(30);
  /** Shorter, and apart from the other: songs can often still be downloaded while searches are refused. */
  static final Duration SEARCH_LENGTH = Duration.ofMinutes(10);

  private volatile Instant until = Instant.EPOCH;
  private final Map<SearchSource, Instant> searchUntil = new ConcurrentHashMap<>();

  void begin() {
    until = Instant.now().plus(LENGTH);
  }

  void beginForSearch(SearchSource source) {
    searchUntil.put(source, Instant.now().plus(SEARCH_LENGTH));
  }

  void end() {
    until = Instant.EPOCH;
    searchUntil.clear();
  }

  public boolean isActive() {
    return Instant.now().isBefore(until);
  }

  public boolean isActiveForSearch(SearchSource source) {
    return Instant.now().isBefore(searchUntil.getOrDefault(source, Instant.EPOCH));
  }
}
