package com.sonetopia.service;

import org.springframework.http.HttpStatus;

import com.sonetopia.model.ErrorCode;

/** The video itself cannot be played any more: deleted, private, or released again under another link. */
public class VideoUnavailableException extends ApiException {

  public VideoUnavailableException() {
    super(ErrorCode.VIDEO_UNAVAILABLE, HttpStatus.UNPROCESSABLE_CONTENT, "This video is not available");
  }
}
