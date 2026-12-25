package com.sonetopia.command;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

import com.sonetopia.entity.Audio;
import com.sonetopia.entity.User;
import com.sonetopia.repository.AudioRepository;
import com.sonetopia.repository.UserRepository;
import com.sonetopia.service.AudioMetadataService;
import com.sonetopia.service.LocalAudioStorageService;

@SpringBootTest
class FixMp3DurationsRunnerTest {

  /** Lasts 8 seconds and does not say so. */
  private static final String GUESSED = "variable-bitrate.mp3";
  /** Says how long it is. */
  private static final String DESCRIBED = "ytdlp-tagged.mp3";

  @Autowired
  private FixMp3DurationsRunner runner;

  @Autowired
  private AudioRepository audioRepository;

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private LocalAudioStorageService storageService;

  @Autowired
  private AudioMetadataService metadataService;

  private User user;

  @BeforeEach
  void setUp() {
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
  }

  @Test
  void doesNothingWithoutTheOption() throws Exception {
    Audio audio = audio(GUESSED, 2);
    byte[] before = Files.readAllBytes(file(audio));

    runner.run(new DefaultApplicationArguments());

    assertEquals(2, stored(audio).getDuration());
    assertArrayEquals(before, Files.readAllBytes(file(audio)));
  }

  @Test
  void writesTheLengthIntoTheFileAndTheDatabase() throws Exception {
    Audio audio = audio(GUESSED, 2);

    runner.run(new DefaultApplicationArguments("--fix-mp3-durations"));

    assertFalse(metadataService.isDurationMissing(file(audio)));
    Audio stored = stored(audio);
    assertEquals(8, stored.getDuration());
    assertEquals(audio.getFileSize(), stored.getFileSize());
    assertEquals(audio.getTitle(), stored.getTitle());
  }

  @Test
  void onlyCorrectsTheDatabaseWhenTheFileIsFine() throws Exception {
    Audio audio = audio(DESCRIBED, 99);
    byte[] before = Files.readAllBytes(file(audio));

    runner.run(new DefaultApplicationArguments("--fix-mp3-durations"));

    assertEquals(metadataService.getDurationInSeconds(file(audio)), stored(audio).getDuration());
    assertArrayEquals(before, Files.readAllBytes(file(audio)));
  }

  @Test
  void dryRunChangesNothing() throws Exception {
    Audio audio = audio(GUESSED, 2);
    byte[] before = Files.readAllBytes(file(audio));

    runner.run(new DefaultApplicationArguments("--fix-mp3-durations", "--dry-run"));

    assertEquals(2, stored(audio).getDuration());
    assertArrayEquals(before, Files.readAllBytes(file(audio)));
  }

  @Test
  void goesOnAfterAFileThatIsGone() throws Exception {
    Audio gone = audio(GUESSED, 2);
    Files.delete(file(gone));
    Audio audio = audio(GUESSED, 2);

    runner.run(new DefaultApplicationArguments("--fix-mp3-durations"));

    assertEquals(2, stored(gone).getDuration());
    assertEquals(8, stored(audio).getDuration());
  }

  @Test
  void limitCorrectsOnlyThatMany() throws Exception {
    Audio first = audio(GUESSED, 2);
    Audio second = audio(GUESSED, 2);

    runner.run(new DefaultApplicationArguments("--fix-mp3-durations", "--limit=1"));

    assertEquals(8, stored(first).getDuration());
    assertEquals(2, stored(second).getDuration());
    assertTrue(metadataService.isDurationMissing(file(second)));
  }

  private Audio stored(Audio audio) {
    return audioRepository.findById(audio.getId()).orElseThrow();
  }

  private Path file(Audio audio) {
    return storageService.resolveStorageKey(audio.getStorageKey());
  }

  private Audio audio(String resource, int duration) throws Exception {
    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(user);
    audio.setTitle("song");
    audio.setStorageKey("users/" + user.getId() + "/audio/" + audio.getId() + "/audio.mp3");
    audio.setMimeType("audio/mpeg");
    audio.setDuration(duration);
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());

    Files.createDirectories(file(audio).getParent());
    try (InputStream inputStream = new ClassPathResource("audio/" + resource).getInputStream()) {
      Files.copy(inputStream, file(audio));
    }
    audio.setFileSize(Files.size(file(audio)));
    return audioRepository.save(audio);
  }
}
