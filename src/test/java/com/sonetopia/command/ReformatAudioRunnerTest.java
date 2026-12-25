package com.sonetopia.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.entity.Audio;
import com.sonetopia.entity.User;
import com.sonetopia.repository.AudioRepository;
import com.sonetopia.repository.UserRepository;
import com.sonetopia.service.LocalAudioStorageService;
import com.sonetopia.service.VideoUnavailableException;
import com.sonetopia.service.YtDlpService;

@SpringBootTest
class ReformatAudioRunnerTest {

  private static final int OLD_SIZE = 200_000;
  private static final String YOUTUBE_URL = "https://www.youtube.com/watch?v=9qnqYL0eNNI";
  private static final String GONE_URL = "https://www.youtube.com/watch?v=Os4HO32m4iM";

  @Autowired
  private ReformatAudioRunner runner;

  @Autowired
  private AudioRepository audioRepository;

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private LocalAudioStorageService storageService;

  @MockitoBean
  private YtDlpService ytDlpService;

  private User user;

  @BeforeEach
  void setUp() throws Exception {
    audioRepository.deleteAll();
    userRepository.deleteAll();

    user = new User();
    user.setUsername("test");
    user.setName("Test User");
    user.setEmail("test@gmail.com");
    user.setPassword("unused");
    user.setStorageUsed(0L);
    user.setIsAdmin(false);
    user.setEmailVerifiedAt(LocalDateTime.now());
    user.setCreatedAt(LocalDateTime.now());
    user.setUpdatedAt(LocalDateTime.now());
    userRepository.save(user);

    when(ytDlpService.download(anyString(), any(), anyBoolean())).thenAnswer(call -> {
      Path file = call.<Path>getArgument(1).resolve("audio.m4a");
      try (InputStream inputStream = new ClassPathResource("audio/tone.m4a").getInputStream()) {
        Files.copy(inputStream, file);
      }
      return file;
    });
  }

  @Test
  void doesNothingWithoutTheOption() throws Exception {
    Audio audio = audio("song", YOUTUBE_URL, 3, OLD_SIZE);

    runner.run(new DefaultApplicationArguments());

    assertUntouched(audio);
    verify(ytDlpService, never()).download(anyString(), any(), anyBoolean());
  }

  @Test
  void replacesTheMp3WithTheOriginalAndGivesTheSpaceBack() throws Exception {
    Audio audio = audio("song", YOUTUBE_URL, 3, OLD_SIZE);

    runner.run(new DefaultApplicationArguments("--reformat-audio"));

    Audio saved = audioRepository.findById(audio.getId()).orElseThrow();
    Path file = storageService.resolveStorageKey(saved.getStorageKey());
    assertTrue(saved.getStorageKey().endsWith("/audio.m4a"));
    assertEquals("audio/mp4", saved.getMimeType());
    assertEquals(Files.size(file), saved.getFileSize());
    assertEquals(3, saved.getDuration());
    assertEquals(audio.getTitle(), saved.getTitle());
    assertFalse(Files.exists(storageService.resolveStorageKey(audio.getStorageKey())));
    assertEquals(saved.getFileSize(), userRepository.findById(user.getId()).orElseThrow().getStorageUsed());
  }

  @Test
  void leavesUploadsAndOtherSitesAlone() throws Exception {
    Audio upload = audio("upload", null, 3, OLD_SIZE);
    Audio soundcloud = audio("soundcloud", "https://soundcloud.com/coldplay/yellow", 3, OLD_SIZE);

    runner.run(new DefaultApplicationArguments("--reformat-audio"));

    assertUntouched(upload);
    assertUntouched(soundcloud);
    verify(ytDlpService, never()).download(anyString(), any(), anyBoolean());
  }

  @Test
  void runningItAgainFetchesNothing() throws Exception {
    audio("song", YOUTUBE_URL, 3, OLD_SIZE);

    runner.run(new DefaultApplicationArguments("--reformat-audio"));
    runner.run(new DefaultApplicationArguments("--reformat-audio"));

    verify(ytDlpService, times(1)).download(anyString(), any(), anyBoolean());
  }

  @Test
  void dryRunChangesNothing() throws Exception {
    Audio audio = audio("song", YOUTUBE_URL, 3, OLD_SIZE);

    runner.run(new DefaultApplicationArguments("--reformat-audio", "--dry-run"));

    assertUntouched(audio);
    verify(ytDlpService, never()).download(anyString(), any(), anyBoolean());
  }

  @Test
  void keepsTheOldFileWhenTheDownloadIsAnotherRecording() throws Exception {
    Audio audio = audio("song", YOUTUBE_URL, 240, OLD_SIZE);

    runner.run(new DefaultApplicationArguments("--reformat-audio"));

    assertUntouched(audio);
  }

  @Test
  void keepsTheOldFileWhenTheOriginalIsNotSmaller() throws Exception {
    Audio audio = audio("song", YOUTUBE_URL, 3, 500);

    runner.run(new DefaultApplicationArguments("--reformat-audio"));

    assertUntouched(audio);
  }

  @Test
  void stopsAfterARowOfFailuresAndKeepsEveryFile() throws Exception {
    doThrow(new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Unable to fetch from the provided URL"))
      .when(ytDlpService).download(anyString(), any(), anyBoolean());
    Audio first = audio("first", YOUTUBE_URL, 3, OLD_SIZE);
    for (int index = 0; index < ReformatAudioRunner.MAX_FAILURES_IN_A_ROW + 2; index++) {
      audio("song " + index, YOUTUBE_URL, 3, OLD_SIZE);
    }

    runner.run(new DefaultApplicationArguments("--reformat-audio"));

    assertUntouched(first);
    verify(ytDlpService, times(ReformatAudioRunner.MAX_FAILURES_IN_A_ROW)).download(anyString(), any(), anyBoolean());
  }

  @Test
  void goesPastAWholeAlbumThatIsGoneFromYouTube() throws Exception {
    doThrow(new VideoUnavailableException()).when(ytDlpService).download(eq(GONE_URL), any(), anyBoolean());
    when(ytDlpService.canReachYouTube()).thenReturn(true);
    Audio gone = audio("gone", GONE_URL, 3, OLD_SIZE);
    for (int index = 1; index < ReformatAudioRunner.MAX_FAILURES_IN_A_ROW + 2; index++) {
      audio("gone " + index, GONE_URL, 3, OLD_SIZE);
    }
    Audio last = audio("last", YOUTUBE_URL, 3, OLD_SIZE);

    runner.run(new DefaultApplicationArguments("--reformat-audio"));

    assertUntouched(gone);
    assertEquals("audio/mp4", audioRepository.findById(last.getId()).orElseThrow().getMimeType());
    verify(ytDlpService, times(1)).canReachYouTube();
  }

  @Test
  void stopsWhenYouTubeCallsEveryVideoUnavailable() throws Exception {
    doThrow(new VideoUnavailableException()).when(ytDlpService).download(anyString(), any(), anyBoolean());
    when(ytDlpService.canReachYouTube()).thenReturn(false);
    for (int index = 0; index < ReformatAudioRunner.MAX_FAILURES_IN_A_ROW + 2; index++) {
      audio("song " + index, YOUTUBE_URL, 3, OLD_SIZE);
    }

    runner.run(new DefaultApplicationArguments("--reformat-audio"));

    verify(ytDlpService, times(ReformatAudioRunner.MAX_FAILURES_IN_A_ROW)).download(anyString(), any(), anyBoolean());
  }

  @Test
  void limitTriesOnlyThatMany() throws Exception {
    audio("first", YOUTUBE_URL, 3, OLD_SIZE);
    audio("second", YOUTUBE_URL, 3, OLD_SIZE);

    runner.run(new DefaultApplicationArguments("--reformat-audio", "--limit=1"));

    verify(ytDlpService, times(1)).download(anyString(), any(), anyBoolean());
  }

  private void assertUntouched(Audio audio) throws Exception {
    Audio saved = audioRepository.findById(audio.getId()).orElseThrow();
    assertEquals(audio.getStorageKey(), saved.getStorageKey());
    assertEquals("audio/mpeg", saved.getMimeType());
    assertEquals(audio.getFileSize(), saved.getFileSize());
    Path file = storageService.resolveStorageKey(audio.getStorageKey());
    assertEquals(audio.getFileSize(), Files.size(file));
    assertFalse(Files.exists(file.resolveSibling("audio.m4a")));
  }

  /** Stores an audio whose file has the given size; its content does not matter to the command. */
  private Audio audio(String title, String sourceUrl, int duration, int size) throws Exception {
    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(user);
    audio.setTitle(title);
    audio.setSourceUrl(sourceUrl);
    audio.setStorageKey("users/" + user.getId() + "/audio/" + audio.getId() + "/audio.mp3");
    audio.setMimeType("audio/mpeg");
    audio.setFileSize((long) size);
    audio.setDuration(duration);
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());

    Path file = storageService.resolveStorageKey(audio.getStorageKey());
    Files.createDirectories(file.getParent());
    Files.write(file, new byte[size]);

    user = userRepository.findById(user.getId()).orElseThrow();
    user.setStorageUsed(user.getStorageUsed() + size);
    userRepository.save(user);
    return audioRepository.save(audio);
  }
}
