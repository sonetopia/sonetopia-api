package com.sonetopia.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** YouTube answers, but not this server: nothing is wrong with the link or the search, and it passes. */
public class YouTubeRefusedException extends ResponseStatusException {

  public YouTubeRefusedException() {
    super(HttpStatus.BAD_GATEWAY, "YouTube is refusing this server right now");
  }
}
