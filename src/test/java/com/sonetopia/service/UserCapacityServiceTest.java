package com.sonetopia.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

import com.sonetopia.entity.User;
import com.sonetopia.model.SeatsResponse;
import com.sonetopia.repository.UserRepository;

class UserCapacityServiceTest {

  private static final long DAY_MS = 86_400_000L;

  private UserCapacityService service(long max, long verified, long reserved) {
    return service(max, verified, reserved, 0);
  }

  private UserCapacityService service(long max, long verified, long reserved, long waiting) {
    UserRepository repository = mock(UserRepository.class);
    when(repository.countByEmailVerifiedAtIsNotNull()).thenReturn(verified);
    when(repository.countByEmailVerifiedAtIsNullAndEmailVerificationSentAtAfter(any())).thenReturn(reserved);
    when(repository.countByEmailVerifiedAtIsNullAndEmailVerificationSentAtIsNull()).thenReturn(waiting);
    return new UserCapacityService(repository, max, DAY_MS);
  }

  @Test
  void reservedInvitationsTakeSeats() {
    UserCapacityService service = service(10, 7, 2);
    assertEquals(1, service.freeSeats());
    assertTrue(service.hasFreeSeat());
  }

  @Test
  void noSeatWhenVerifiedAndReservedFillTheLimit() {
    assertFalse(service(10, 8, 2).hasFreeSeat());
  }

  @Test
  void newcomersOnlyGetWhatTheWaitingListLeaves() {
    assertFalse(service(10, 7, 0, 5).hasFreeSeat());
    assertFalse(service(10, 7, 0, 3).hasFreeSeat());
    assertTrue(service(10, 7, 0, 2).hasFreeSeat());
    // the invite command still sees every free seat
    assertEquals(3, service(10, 7, 0, 5).freeSeats());
    assertTrue(service(0, 7, 0, 5).hasFreeSeat());
  }

  @Test
  void verifyingOnlyLooksAtVerifiedUsers() {
    assertTrue(service(10, 9, 5).canVerify());
    assertFalse(service(10, 10, 0).canVerify());
  }

  @Test
  void zeroMeansNoLimit() {
    UserCapacityService service = service(0, 5_000, 0);
    assertTrue(service.hasFreeSeat());
    assertTrue(service.canVerify());
  }

  @Test
  void saysHowFullItIs() {
    assertEquals(new SeatsResponse(7, 10L, 1L, 4), service(10, 7, 2, 4).seats());
    assertEquals(new SeatsResponse(12, 10L, 0L, 0), service(10, 12, 0).seats());
    assertEquals(new SeatsResponse(5_000, null, null, 0), service(0, 5_000, 0).seats());
  }

  @Test
  void tellsWaitlistedFromInvited() {
    User waiting = new User();
    assertTrue(UserCapacityService.isWaitlisted(waiting));

    User invited = new User();
    invited.setEmailVerificationSentAt(LocalDateTime.now());
    assertFalse(UserCapacityService.isWaitlisted(invited));
    assertTrue(service(10, 0, 0).holdsReservation(invited));

    invited.setEmailVerificationSentAt(LocalDateTime.now().minusDays(2));
    assertFalse(service(10, 0, 0).holdsReservation(invited));
  }
}
