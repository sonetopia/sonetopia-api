package com.sonetopia.model;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** One song of a playlist elsewhere: listed in the preview, and sent back when it is picked. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PlaylistSong {

  @NotBlank(message = "Title is required")
  @Size(max = 255, message = "Title must be less than or equal to 255 characters")
  private String title;

  @Size(max = 255, message = "Author must be less than or equal to 255 characters")
  private String author;

  /** In seconds. */
  @Min(value = 1, message = "Duration must be positive")
  @Max(value = 86400, message = "Duration must be at most a day")
  private Integer duration;

  /** Null for a Spotify song, which is only looked up on YouTube once its turn comes. */
  @Size(max = 2048, message = "URL must be at most 2048 characters")
  private String url;

  /** What the song will roughly take of the storage quota, 0 when it is in the library already. */
  private Long estimatedBytes;

  private Boolean inLibrary;
}
