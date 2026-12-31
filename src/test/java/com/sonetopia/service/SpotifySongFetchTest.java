package com.sonetopia.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.entity.User;
import com.sonetopia.model.FetchAudioRequest;
import com.sonetopia.model.FetchedAudioResponse;
import com.sonetopia.model.PlaylistSong;
import com.sonetopia.model.SearchResultResponse;
import com.sonetopia.model.SearchSource;

/** A link to a song on Spotify, which becomes the same song from YouTube. */
@SpringBootTest
class SpotifySongFetchTest {

  private static final String LINK = "https://open.spotify.com/track/0123456789abcdefABCDEF?si=abc";
  private static final String VIDEO = SourceUrls.YOUTUBE_WATCH_URL + "ddddddddddd";

  @Autowired private AudioService audioService;
  @Autowired private LocalAudioStorageService storageService;

  @MockitoBean private YtDlpService ytDlpService;
  @MockitoBean private SpotifyReader spotifyReader;
  @MockitoBean private GithubOAuthClient githubOAuthClient;

  private User user;

  @BeforeEach
  void setUp() {
    user = new User();
    user.setId(UUID.randomUUID());
    when(spotifyReader.readSong("track/0123456789abcdefABCDEF")).thenReturn(
      PlaylistSong.builder().title("Daylight").author("Joji, Diplo").duration(164).build());
  }

  @Test
  void fetchesTheSongFromYouTubeUnderSpotifysName() throws Exception {
    when(ytDlpService.search(eq(SearchSource.YOUTUBE), eq("Daylight Joji"), anyInt())).thenReturn(List.of(
      SearchResultResponse.builder().title("Joji & Diplo - Daylight (Official Audio)").uploader("88rising").duration(165)
        .url("https://www.youtube.com/watch?v=ddddddddddd").build()));
    when(ytDlpService.download(eq(VIDEO), any(), eq(true))).thenAnswer(call -> copyTone(call.getArgument(1)));

    FetchedAudioResponse fetched = audioService.fetch(new FetchAudioRequest(LINK, true), user);

    assertEquals("Daylight", fetched.getTitle());
    assertEquals("Joji, Diplo", fetched.getAuthor());
    assertEquals(VIDEO, storageService.readTempSourceUrl(user.getId(), fetched.getTempId()).orElseThrow());
    storageService.deleteTempDirectory(user.getId(), fetched.getTempId());
  }

  @Test
  void saysThatYouTubeDoesNotHaveTheSong() throws Exception {
    when(ytDlpService.search(any(), anyString(), anyInt())).thenReturn(List.of());

    ResponseStatusException exception = assertThrows(ResponseStatusException.class,
      () -> audioService.fetch(new FetchAudioRequest(LINK, true), user));

    assertEquals(422, exception.getStatusCode().value());
    assertEquals("This song was not found on YouTube", exception.getReason());
    verify(ytDlpService, never()).download(anyString(), any(), anyBoolean());
  }

  private static Path copyTone(Path directory) throws Exception {
    Path file = directory.resolve("audio.m4a");
    try (InputStream inputStream = new ClassPathResource("audio/tone.m4a").getInputStream()) {
      Files.copy(inputStream, file);
    }
    return file;
  }
}
