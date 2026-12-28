package com.sonetopia.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.sonetopia.entity.User;
import com.sonetopia.model.PlaylistImportResponse;
import com.sonetopia.model.PlaylistPreviewRequest;
import com.sonetopia.model.PlaylistPreviewResponse;
import com.sonetopia.model.StartPlaylistImportRequest;
import com.sonetopia.model.WebResponse;
import com.sonetopia.service.PlaylistImportService;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
public class PlaylistImportController {

  private final PlaylistImportService playlistImportService;

  @PostMapping(path = "/api/v1/playlist-imports/preview", consumes = "application/json", produces = "application/json")
  public WebResponse<PlaylistPreviewResponse> preview(@AuthenticationPrincipal User user, @RequestBody PlaylistPreviewRequest request) {
    return WebResponse.<PlaylistPreviewResponse>builder().data(playlistImportService.preview(request, user)).build();
  }

  @PostMapping(path = "/api/v1/playlist-imports", consumes = "application/json", produces = "application/json")
  public WebResponse<PlaylistImportResponse> start(@AuthenticationPrincipal User user, @RequestBody StartPlaylistImportRequest request) {
    return WebResponse.<PlaylistImportResponse>builder().data(playlistImportService.start(request, user)).build();
  }

  @GetMapping(path = "/api/v1/playlist-imports", produces = "application/json")
  public WebResponse<List<PlaylistImportResponse>> list(@AuthenticationPrincipal User user) {
    return WebResponse.<List<PlaylistImportResponse>>builder().data(playlistImportService.list(user)).build();
  }

  @PostMapping(path = "/api/v1/playlist-imports/{importId}/retry", produces = "application/json")
  public WebResponse<PlaylistImportResponse> retry(@AuthenticationPrincipal User user, @PathVariable("importId") UUID importId) {
    return WebResponse.<PlaylistImportResponse>builder().data(playlistImportService.retry(importId, user)).build();
  }

  @DeleteMapping(path = "/api/v1/playlist-imports/{importId}", produces = "application/json")
  public WebResponse<UUID> delete(@AuthenticationPrincipal User user, @PathVariable("importId") UUID importId) {
    playlistImportService.delete(importId, user);
    return WebResponse.<UUID>builder().data(importId).build();
  }
}
