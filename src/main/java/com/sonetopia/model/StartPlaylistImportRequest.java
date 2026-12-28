package com.sonetopia.model;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StartPlaylistImportRequest {

  @NotNull(message = "Source is required")
  private PlaylistSource source;

  @NotBlank(message = "Title is required")
  @Size(max = 255, message = "Title must be less than or equal to 255 characters")
  private String title;

  @NotEmpty(message = "Pick at least one song")
  @Size(max = 200, message = "Pick at most 200 songs")
  private List<@Valid @NotNull(message = "Song is required") PlaylistSong> songs;

  // Wrapper type on purpose, see FetchAudioRequest.
  private Boolean withThumbnail;
}
