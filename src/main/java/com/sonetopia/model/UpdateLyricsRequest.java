package com.sonetopia.model;

import jakarta.validation.constraints.Positive;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateLyricsRequest {

  /** LRCLIB record id, or null for "no lyrics" (pinned) / "not matched" (not pinned). */
  @Positive(message = "LRCLIB id must be a positive number")
  private Long lrclibId;

  // Wrapper type on purpose: Jackson 3 rejects a missing primitive boolean (FAIL_ON_NULL_FOR_PRIMITIVES).
  @Getter(AccessLevel.NONE)
  private Boolean pinned;

  public boolean isPinned() {
    return Boolean.TRUE.equals(pinned);
  }
}
