package com.sonetopia.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.model.ErrorCode;
import com.sonetopia.model.WebResponse;
import com.sonetopia.service.ApiException;
import com.sonetopia.service.WaitlistedException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorControllerTest {

  private final ErrorController controller = new ErrorController();

  @Test
  void sendsTheCodeNextToTheMessage() {
    var response = controller.responseStatusException(
      new ApiException(ErrorCode.USERNAME_TAKEN, HttpStatus.CONFLICT, "Username already exists")
    );

    assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
    assertEquals("Username already exists", response.getBody().getErrors());
    assertEquals(ErrorCode.USERNAME_TAKEN, response.getBody().getCode());
  }

  @Test
  void waitlistKeepsItsMessageForOlderClients() {
    WebResponse<String> body = controller.responseStatusException(new WaitlistedException()).getBody();

    assertEquals(ErrorCode.REGISTRATION_CLOSED, body.getCode());
    assertTrue(body.getErrors().startsWith("Registration is closed"));
  }

  @Test
  void errorsWithoutACodeStillHaveAMessage() {
    WebResponse<String> body = controller
      .responseStatusException(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Something else"))
      .getBody();

    assertEquals("Something else", body.getErrors());
    assertNull(body.getCode());
  }
}
