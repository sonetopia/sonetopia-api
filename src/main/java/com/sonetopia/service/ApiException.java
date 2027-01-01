package com.sonetopia.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.model.ErrorCode;

/** An error for the client: a stable code to translate by, and an English message. */
public class ApiException extends ResponseStatusException {

  private final ErrorCode code;

  public ApiException(ErrorCode code, HttpStatus status, String reason) {
    this(code, status, reason, null);
  }

  public ApiException(ErrorCode code, HttpStatus status, String reason, Throwable cause) {
    super(status, reason, cause);
    this.code = code;
  }

  public ErrorCode getCode() {
    return code;
  }
}
