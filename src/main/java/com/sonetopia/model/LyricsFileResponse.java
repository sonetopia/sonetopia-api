package com.sonetopia.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LyricsFileResponse {

  /** The file as UTF-8 text: LRC (synced) or plain lyrics. */
  private String content;

  private Integer version;
}
