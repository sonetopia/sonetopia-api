package com.sonetopia.service;

import org.springframework.http.HttpStatus;

import com.sonetopia.model.ErrorCode;

/**
 * The account exists but has no seat yet. Services that throw it list it in
 * {@code noRollbackFor}, so the account (the waiting list entry) is still saved.
 * The message starts with "Registration is closed" because older web app versions recognise it by that.
 */
public class WaitlistedException extends ApiException {

  public WaitlistedException() {
    super(
      ErrorCode.REGISTRATION_CLOSED,
      HttpStatus.FORBIDDEN,
      "Registration is closed: Sonetopia is full for now. You are on the waiting list, "
        + "and we will email you when a seat opens."
    );
  }
}
