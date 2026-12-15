package com.sonetopia.controller;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.sonetopia.model.WebResponse;
import com.sonetopia.entity.User;
import com.sonetopia.model.AudioCoverResponse;
import com.sonetopia.model.AudioResponse;
import com.sonetopia.model.CreateAudioRequest;
import com.sonetopia.model.CreateAudioFromTempRequest;
import com.sonetopia.model.FetchAudioRequest;
import com.sonetopia.model.FetchedAudioResponse;
import com.sonetopia.model.LyricsFileResponse;
import com.sonetopia.model.UpdateAudioRequest;
import com.sonetopia.model.UpdateLyricsRequest;
import com.sonetopia.model.SearchResponse;
import com.sonetopia.service.AudioService;
import com.sonetopia.service.SearchService;

@RestController 
public class AudioController {

  @Autowired 
  private AudioService audioService;

  @Autowired
  private SearchService searchService;

  @PostMapping(path= "/api/v1/audio", consumes = "multipart/form-data", produces = "application/json")
  public WebResponse<AudioResponse> create(@AuthenticationPrincipal User user, @ModelAttribute CreateAudioRequest request) throws IOException  {
    AudioResponse audioResponse = audioService.create(request, user);
    return WebResponse.<AudioResponse>builder().data(audioResponse).build();
  }

  @PostMapping(path = "/api/v1/audio", consumes = "application/json", produces = "application/json")
  public WebResponse<AudioResponse> createFromTemp(@AuthenticationPrincipal User user, @RequestBody CreateAudioFromTempRequest request) throws IOException {
    AudioResponse audioResponse = audioService.createFromTemp(request, user);
    return WebResponse.<AudioResponse>builder().data(audioResponse).build();
  }

  @PostMapping(path = "/api/v1/audio/fetch", consumes = "application/json", produces = "application/json")
  public WebResponse<FetchedAudioResponse> fetch(@AuthenticationPrincipal User user, @RequestBody FetchAudioRequest request) throws IOException {
    FetchedAudioResponse fetchedAudioResponse = audioService.fetch(request, user);
    return WebResponse.<FetchedAudioResponse>builder().data(fetchedAudioResponse).build();
  }

  @GetMapping(path = "/api/v1/audio/search", produces = "application/json")
  public WebResponse<SearchResponse> search(
      @AuthenticationPrincipal User user,
      @RequestParam(name = "q", defaultValue = "") String query,
      @RequestParam(name = "limit", defaultValue = "10") int limit,
      @RequestParam(name = "offset", defaultValue = "0") int offset,
      @RequestParam(name = "source", required = false) String source
  ) {
    SearchResponse searchResponse = searchService.search(user, query, source, limit, offset);
    return WebResponse.<SearchResponse>builder().data(searchResponse).build();
  }

  @GetMapping (path = "/api/v1/audio/{audioId}", produces = "application/json")
  public WebResponse<AudioResponse> get(@AuthenticationPrincipal User user, @PathVariable("audioId") UUID audioId) {
    AudioResponse audioResponse = audioService.get(audioId, user);
    return WebResponse.<AudioResponse>builder().data(audioResponse).build();
  }

  @PutMapping(path = "/api/v1/audio/{audioId}", consumes = "multipart/form-data", produces = "application/json")
  public WebResponse<AudioResponse> update(@AuthenticationPrincipal User user, @PathVariable("audioId") UUID audioId, @ModelAttribute UpdateAudioRequest request) throws IOException {
    AudioResponse audioResponse = audioService.update(audioId, request, user);
    return WebResponse.<AudioResponse>builder().data(audioResponse).build();
  }

  @PutMapping(path = "/api/v1/audio/{audioId}/lyrics", consumes = "application/json", produces = "application/json")
  public WebResponse<AudioResponse> updateLyrics(@AuthenticationPrincipal User user, @PathVariable("audioId") UUID audioId, @RequestBody UpdateLyricsRequest request) {
    AudioResponse audioResponse = audioService.updateLyrics(audioId, request, user);
    return WebResponse.<AudioResponse>builder().data(audioResponse).build();
  }

  @DeleteMapping(path = "/api/v1/audio/{audioId}/cover", produces = "application/json")
  public WebResponse<AudioResponse> removeCover(@AuthenticationPrincipal User user, @PathVariable("audioId") UUID audioId) {
    AudioResponse audioResponse = audioService.removeCover(audioId, user);
    return WebResponse.<AudioResponse>builder().data(audioResponse).build();
  }

  @PutMapping(path = "/api/v1/audio/{audioId}/lyrics-file", consumes = "multipart/form-data", produces = "application/json")
  public WebResponse<AudioResponse> setLyricsFile(@AuthenticationPrincipal User user, @PathVariable("audioId") UUID audioId, @RequestParam("lyricsFile") MultipartFile lyricsFile) throws IOException {
    AudioResponse audioResponse = audioService.setLyricsFile(audioId, lyricsFile, user);
    return WebResponse.<AudioResponse>builder().data(audioResponse).build();
  }

  @GetMapping(path = "/api/v1/audio/{audioId}/lyrics-file", produces = "application/json")
  public WebResponse<LyricsFileResponse> getLyricsFile(@AuthenticationPrincipal User user, @PathVariable("audioId") UUID audioId) throws IOException {
    LyricsFileResponse lyricsFileResponse = audioService.getLyricsFile(audioId, user);
    return WebResponse.<LyricsFileResponse>builder().data(lyricsFileResponse).build();
  }

  @DeleteMapping(path = "/api/v1/audio/{audioId}/lyrics-file", produces = "application/json")
  public WebResponse<AudioResponse> removeLyricsFile(@AuthenticationPrincipal User user, @PathVariable("audioId") UUID audioId) {
    AudioResponse audioResponse = audioService.removeLyricsFile(audioId, user);
    return WebResponse.<AudioResponse>builder().data(audioResponse).build();
  }

  @DeleteMapping(path = "/api/v1/audio/{audioId}", produces = "application/json")
  public WebResponse<String> delete(@AuthenticationPrincipal User user, @PathVariable("audioId") UUID audioId) {
    audioService.delete(audioId, user);
    return WebResponse.<String>builder().data("Audio deleted successfully").build();
  }

  @GetMapping (path = "/api/v1/audio/{audioId}/cover", produces = "application/json")
  public WebResponse<AudioCoverResponse> getCover(@AuthenticationPrincipal User user, @PathVariable("audioId") UUID audioId) {
    AudioCoverResponse audioCoverResponse = audioService.getCover(audioId, user);
    return WebResponse.<AudioCoverResponse>builder().data(audioCoverResponse).build();
  }

  @GetMapping (path = "/api/v1/audio", produces = "application/json")
  public WebResponse<List<AudioResponse>> list(@AuthenticationPrincipal User user) {
    List<AudioResponse> audioResponses = audioService.list(user);
    return WebResponse.<List<AudioResponse>>builder().data(audioResponses).build();
  }
}
