package com.sonetopia.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** The video itself cannot be played any more: deleted, private, or released again under another link. */
public class VideoUnavailableException extends ResponseStatusException {

  public VideoUnavailableException() {
    super(HttpStatus.UNPROCESSABLE_CONTENT, "Unable to fetch from the provided URL");
  }
}
