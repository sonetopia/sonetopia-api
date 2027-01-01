package com.sonetopia.service;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import com.sonetopia.model.ErrorCode;
import com.sonetopia.entity.Playlist;
import com.sonetopia.entity.User;
import com.sonetopia.model.CreatePlaylistRequest;
import com.sonetopia.model.PlaylistCoverResponse;
import com.sonetopia.model.PlaylistResponse;
import com.sonetopia.model.UpdatePlaylistCoverRequest;
import com.sonetopia.repository.PlaylistRepository;

@Service 
public class PlaylistService {

  @Autowired 
  private PlaylistRepository playlistRepository;
  
  @Autowired 
  private ValidationService validationService;

  @Autowired
  private LocalAudioStorageService localAudioStorageService;

  @Autowired
  private StorageQuotaService storageQuotaService;

  private PlaylistResponse toPlaylistResponse(Playlist playlist) {
    return PlaylistResponse.builder()
        .id(playlist.getId())
        .title(playlist.getTitle())
        .coverVersion(playlist.getCoverStorageKey() == null ? null : playlist.getCoverVersion())
        .createdAt(playlist.getCreatedAt())
        .updatedAt(playlist.getUpdatedAt())
        .build();
  }

  @Transactional 
  public PlaylistResponse create(CreatePlaylistRequest request, User user) {
    validationService.validate(request);

    Playlist playlist = new Playlist();
    playlist.setUser(user);
    playlist.setTitle(request.getTitle());
    playlist.setCreatedAt(LocalDateTime.now());
    playlist.setUpdatedAt(LocalDateTime.now());

    playlistRepository.save(playlist);

    return toPlaylistResponse(playlist);
  }

  @Transactional(readOnly = true) 
  public PlaylistResponse get(UUID playlistId, User user) {
    Playlist playlist = playlistRepository.findByIdAndUser(playlistId, user)
        .orElseThrow(() -> new ApiException(ErrorCode.PLAYLIST_NOT_FOUND, HttpStatus.NOT_FOUND, "Playlist not found"));

    return toPlaylistResponse(playlist);
  }

  @Transactional
  public PlaylistResponse update(UUID playlistId, CreatePlaylistRequest request, User user) {
    validationService.validate(request);

    Playlist playlist = playlistRepository.findByIdAndUser(playlistId, user)
        .orElseThrow(() -> new ApiException(ErrorCode.PLAYLIST_NOT_FOUND, HttpStatus.NOT_FOUND, "Playlist not found"));

    playlist.setTitle(request.getTitle());
    playlist.setUpdatedAt(LocalDateTime.now());

    playlistRepository.save(playlist);

    return toPlaylistResponse(playlist);
  }

  @Transactional
  public void delete(UUID playlistId, User user) {
    Playlist playlist = playlistRepository.findByIdAndUser(playlistId, user)
        .orElseThrow(() -> new ApiException(ErrorCode.PLAYLIST_NOT_FOUND, HttpStatus.NOT_FOUND, "Playlist not found"));

    if (playlist.getCoverStorageKey() != null) {
      localAudioStorageService.delete(playlist.getCoverStorageKey());
      storageQuotaService.removeUsage(user, coverSize(playlist));
    }

    playlistRepository.delete(playlist);
  }

  /** Adds or replaces the playlist's own cover. */
  @Transactional(rollbackFor = {IOException.class, RuntimeException.class})
  public PlaylistResponse setCover(UUID playlistId, UpdatePlaylistCoverRequest request, User user) throws IOException {
    Playlist playlist = playlistRepository.findByIdAndUser(playlistId, user)
        .orElseThrow(() -> new ApiException(ErrorCode.PLAYLIST_NOT_FOUND, HttpStatus.NOT_FOUND, "Playlist not found"));

    validationService.validate(request);
    MultipartFile imageCover = request.getImageCover();
    if (imageCover == null || imageCover.isEmpty()) {
      throw new ApiException(ErrorCode.COVER_REQUIRED, HttpStatus.BAD_REQUEST, "Image cover is required");
    }

    long sizeDelta = imageCover.getSize() - coverSize(playlist);
    if (sizeDelta > 0) {
      storageQuotaService.addUsage(user, sizeDelta);
    } else if (sizeDelta < 0) {
      storageQuotaService.removeUsage(user, -sizeDelta);
    }

    String previousKey = playlist.getCoverStorageKey();
    String storageKey = localAudioStorageService.storePlaylistCover(user.getId(), playlist.getId(), imageCover);
    // Another file type gets another name, so the old file would stay behind.
    if (previousKey != null && !previousKey.equals(storageKey)) {
      localAudioStorageService.delete(previousKey);
    }

    playlist.setCoverStorageKey(storageKey);
    playlist.setCoverMimeType(imageCover.getContentType());
    playlist.setCoverFileSize(imageCover.getSize());
    playlist.setCoverVersion(playlist.getCoverVersion() == null ? 1 : playlist.getCoverVersion() + 1);
    playlist.setUpdatedAt(LocalDateTime.now());

    return toPlaylistResponse(playlistRepository.save(playlist));
  }

  @Transactional
  public PlaylistResponse removeCover(UUID playlistId, User user) {
    Playlist playlist = playlistRepository.findByIdAndUser(playlistId, user)
        .orElseThrow(() -> new ApiException(ErrorCode.PLAYLIST_NOT_FOUND, HttpStatus.NOT_FOUND, "Playlist not found"));

    if (playlist.getCoverStorageKey() == null) {
      return toPlaylistResponse(playlist);
    }

    localAudioStorageService.delete(playlist.getCoverStorageKey());
    storageQuotaService.removeUsage(user, coverSize(playlist));

    // cover_version stays, so the next cover gets a number no client has cached.
    playlist.setCoverStorageKey(null);
    playlist.setCoverMimeType(null);
    playlist.setCoverFileSize(null);
    playlist.setUpdatedAt(LocalDateTime.now());

    return toPlaylistResponse(playlistRepository.save(playlist));
  }

  @Transactional(readOnly = true)
  public PlaylistCoverResponse getCover(UUID playlistId, User user) {
    Playlist playlist = playlistRepository.findByIdAndUser(playlistId, user)
        .orElseThrow(() -> new ApiException(ErrorCode.PLAYLIST_NOT_FOUND, HttpStatus.NOT_FOUND, "Playlist not found"));

    if (playlist.getCoverStorageKey() == null) {
      throw new ApiException(ErrorCode.PLAYLIST_COVER_NOT_FOUND, HttpStatus.NOT_FOUND, "Playlist cover not found");
    }

    return PlaylistCoverResponse.builder()
        .id(playlist.getId())
        .mimeType(playlist.getCoverMimeType())
        .fileSize(playlist.getCoverFileSize())
        .coverVersion(playlist.getCoverVersion())
        .signedUrl(localAudioStorageService.createSignedUrl(playlist.getId(), "playlist-cover", Duration.ofMinutes(60)))
        .build();
  }

  private static long coverSize(Playlist playlist) {
    return playlist.getCoverFileSize() == null ? 0L : playlist.getCoverFileSize();
  }

  @Transactional(readOnly = true)
  public List<PlaylistResponse> list(User user) {
    List<Playlist> playlists = playlistRepository.findByUser(user);
    return playlists.stream().map(this::toPlaylistResponse).toList();
  }
}
