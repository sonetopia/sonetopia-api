package com.sonetopia.service;

import com.sonetopia.model.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestParam;

import com.sonetopia.entity.Audio;
import com.sonetopia.entity.Playlist;
import com.sonetopia.repository.AudioRepository;
import com.sonetopia.repository.PlaylistRepository;

@Service 
public class MediaService {

  @Autowired 
  private AudioRepository audioRepository;

  @Autowired
  private PlaylistRepository playlistRepository;

  @Autowired
  private LocalAudioStorageService localAudioStorageService;

  @Autowired
  private Mp3ConversionService mp3ConversionService;

  @Transactional(readOnly = true)
  public ResponseEntity<Resource> getAudio(@RequestParam("id") UUID audioId, @RequestParam("expires") Long expires, @RequestParam("signature") String signature) {
    Audio audio = audioRepository.findById(audioId).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    if (!localAudioStorageService.validateSignedUrl(audioId, "audio", expires, signature)) {
      throw new ApiException(ErrorCode.INVALID_SIGNATURE, HttpStatus.UNAUTHORIZED, "Invalid or expired signature");
    }

    Resource audioResource = localAudioStorageService.load(audio.getStorageKey());
    try {
      return ResponseEntity.ok()
          .header(HttpHeaders.CONTENT_TYPE, audio.getMimeType())
          .header(HttpHeaders.ACCEPT_RANGES, "bytes")
          .contentLength(audioResource.contentLength())
          .body(audioResource);
      
    } catch (IOException e) {
      throw new ApiException(ErrorCode.STREAM_FAILED, HttpStatus.INTERNAL_SERVER_ERROR, "Failed to stream audio", e);
    }
  }

  /**
   * The audio as an MP3, for devices that play nothing else. Converted on request and never kept.
   * Not transactional: a conversion takes seconds and must not hold a database connection meanwhile.
   */
  public ResponseEntity<Resource> getAudioAsMp3(UUID audioId, Long expires, String signature) {
    if (!localAudioStorageService.validateSignedUrl(audioId, "audio", expires, signature)) {
      throw new ApiException(ErrorCode.INVALID_SIGNATURE, HttpStatus.UNAUTHORIZED, "Invalid or expired signature");
    }

    Audio audio = audioRepository.findById(audioId).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));
    if (AudioFormats.MP3.equals(audio.getMimeType())) {
      return getAudio(audioId, expires, signature);
    }

    try {
      Path mp3 = mp3ConversionService.convert(localAudioStorageService.resolveStorageKey(audio.getStorageKey()));
      return ResponseEntity.ok()
          .header(HttpHeaders.CONTENT_TYPE, AudioFormats.MP3)
          .contentLength(Files.size(mp3))
          .body(new InputStreamResource(Files.newInputStream(mp3, StandardOpenOption.DELETE_ON_CLOSE)));
    } catch (IOException e) {
      throw new ApiException(ErrorCode.CONVERSION_FAILED, HttpStatus.INTERNAL_SERVER_ERROR, "Failed to convert audio", e);
    }
  }

  @Transactional(readOnly = true)
  public ResponseEntity<Resource> getImageCover(@RequestParam("id") UUID audioId, @RequestParam("expires") Long expires, @RequestParam("signature") String signature) {
    Audio audio = audioRepository.findById(audioId).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    if (!localAudioStorageService.validateSignedUrl(audioId, "cover", expires, signature)) {
      throw new ApiException(ErrorCode.INVALID_SIGNATURE, HttpStatus.UNAUTHORIZED, "Invalid or expired signature");
    }

    Resource imageCoverResource = localAudioStorageService.load(audio.getCoverStorageKey());
    try {
      return ResponseEntity.ok()
          .header(HttpHeaders.CONTENT_TYPE, audio.getCoverMimeType())
          .contentLength(imageCoverResource.contentLength())
          .body(imageCoverResource);
      
    } catch (IOException e) {
      throw new ApiException(ErrorCode.STREAM_FAILED, HttpStatus.INTERNAL_SERVER_ERROR, "Failed to stream image cover", e);
    }
  }

  @Transactional(readOnly = true)
  public ResponseEntity<Resource> getPlaylistCover(UUID playlistId, Long expires, String signature) {
    if (!localAudioStorageService.validateSignedUrl(playlistId, "playlist-cover", expires, signature)) {
      throw new ApiException(ErrorCode.INVALID_SIGNATURE, HttpStatus.UNAUTHORIZED, "Invalid or expired signature");
    }

    // The cover may have been removed after the URL was signed.
    Playlist playlist = playlistRepository.findById(playlistId)
      .filter(item -> item.getCoverStorageKey() != null)
      .orElseThrow(() -> new ApiException(ErrorCode.PLAYLIST_COVER_NOT_FOUND, HttpStatus.NOT_FOUND, "Playlist cover not found"));

    Resource coverResource = localAudioStorageService.load(playlist.getCoverStorageKey());
    try {
      return ResponseEntity.ok()
          .header(HttpHeaders.CONTENT_TYPE, playlist.getCoverMimeType())
          .contentLength(coverResource.contentLength())
          .body(coverResource);

    } catch (IOException e) {
      throw new ApiException(ErrorCode.STREAM_FAILED, HttpStatus.INTERNAL_SERVER_ERROR, "Failed to stream playlist cover", e);
    }
  }
}
