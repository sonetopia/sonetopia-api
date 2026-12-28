package com.sonetopia.model;

import java.util.List;
import java.util.UUID;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlaylistImportResponse {

  private UUID id;

  private UUID playlistId;

  private String playlistTitle;

  private int total;

  private int done;

  private boolean finished;

  /** True while YouTube refuses this server; the import goes on by itself later. */
  private boolean paused;

  private List<Failure> failures;

  public record Failure(String title, String author, String error) {}
}
