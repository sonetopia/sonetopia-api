package com.sonetopia.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

class AudioMetadataServiceTest {

  private static final Path AUDIO = Path.of("src/test/resources/audio");

  private final AudioMetadataService service = new AudioMetadataService();

  @Test
  void measuresAnMp3WithAVariableBitrateThatDoesNotSayHowLongItIs() throws IOException {
    // 4 quiet seconds, then 4 loud ones: the first frame says nothing about the rest.
    Path file = AUDIO.resolve("variable-bitrate.mp3");

    assertEquals(8, service.getDurationInSeconds(file));
    assertEquals(8, service.read(file).duration());
  }

  @Test
  void readsTheLengthOfOtherFilesFromTheirHeader() throws IOException {
    assertEquals(3, service.getDurationInSeconds(AUDIO.resolve("tone.m4a")));
  }
}
