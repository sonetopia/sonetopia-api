package com.sonetopia.service;

import org.springframework.http.HttpStatus;

import com.sonetopia.model.ErrorCode;

/** YouTube answers, but not this server: nothing is wrong with the link or the search, and it passes. */
public class YouTubeRefusedException extends ApiException {

  public YouTubeRefusedException() {
    super(ErrorCode.YOUTUBE_REFUSED, HttpStatus.BAD_GATEWAY, "YouTube is refusing this server right now");
  }
}
