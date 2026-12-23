package com.sonetopia.model;

import org.springframework.web.multipart.MultipartFile;

import com.sonetopia.validation.ValidImageCover;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class UpdatePlaylistCoverRequest {

  @ValidImageCover(
    maxSize = 1 * 1024 * 1024, // 1 MB
    allowedMimeTypes = {"image/jpeg", "image/png", "image/webp"},
    allowedExtensions = {"jpg", "png", "jpeg", "jfif", "webp"}
  )
  private MultipartFile imageCover;
}
