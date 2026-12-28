package com.sonetopia.model;

import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlaylistPreviewResponse {

  private PlaylistSource source;

  private String title;

  private List<PlaylistSong> songs;

  /** True when the playlist is longer than what can be listed. */
  private boolean truncated;

  /** How many new songs one import may hold. */
  private int maxSongs;
}
