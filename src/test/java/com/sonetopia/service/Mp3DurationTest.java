package com.sonetopia.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Mp3DurationTest {

  /** Seconds a frame of 44.1 kHz lasts. */
  private static final double FRAME = 1152 / 44100.0;
  private static final int KBPS_32 = 1;
  private static final int KBPS_128 = 9;
  private static final int KBPS_320 = 14;

  @TempDir
  private Path directory;

  private final ByteArrayOutputStream mp3 = new ByteArrayOutputStream();

  @Test
  void countsEveryFrameWhateverItsBitrate() throws IOException {
    frames(100, KBPS_32);
    frames(100, KBPS_320);
    frames(50, KBPS_128);

    assertEquals(250 * FRAME, measure(), 1e-9);
  }

  @Test
  void leavesOutTheFrameThatDescribesTheFile() throws IOException {
    byte[] description = frame(KBPS_128);
    System.arraycopy("Xing".getBytes(StandardCharsets.US_ASCII), 0, description, 4 + 32, 4);
    mp3.write(description);
    frames(40, KBPS_128);

    assertEquals(40 * FRAME, measure(), 1e-9);
  }

  @Test
  void skipsTagsEvenWhenTheirCoverLooksLikeAudio() throws IOException {
    byte[] cover = new byte[3 * 417];
    for (int start = 0; start < cover.length; start += 417) {
      System.arraycopy(frame(KBPS_128), 0, cover, start, 417);
    }
    mp3.write(new byte[] {'I', 'D', '3', 3, 0, 0, 0, 0, (byte) (cover.length >> 7), (byte) (cover.length & 0x7F)});
    mp3.write(cover);
    frames(10, KBPS_128);
    mp3.write(Arrays.copyOf("TAGSenja".getBytes(StandardCharsets.US_ASCII), 128));

    assertEquals(10 * FRAME, measure(), 1e-9);
  }

  @Test
  void findsTheNextFrameAfterDamage() throws IOException {
    frames(20, KBPS_128);
    // The start of a frame of the same kind, with nothing behind it.
    mp3.write(Arrays.copyOf(frame(KBPS_128), 100));
    frames(20, KBPS_128);

    // The broken frame runs into the good one after it, which is lost with it.
    assertEquals(40 * FRAME, measure(), FRAME + 1e-9);
  }

  @Test
  void knowsTheShorterFramesOfLowSampleRates() throws IOException {
    // MPEG 2, 22.05 kHz, 64 kbit/s
    for (int index = 0; index < 30; index++) {
      byte[] frame = new byte[72 * 64000 / 22050];
      frame[0] = (byte) 0xFF;
      frame[1] = (byte) 0xF3;
      frame[2] = (byte) 0x80;
      mp3.write(frame);
    }

    assertEquals(30 * 576 / 22050.0, measure(), 1e-9);
  }

  @Test
  void isEmptyWithoutFrames() throws IOException {
    mp3.write("this is not audio".getBytes(StandardCharsets.US_ASCII));

    assertTrue(Mp3Duration.inSeconds(file()).isEmpty());
  }

  private double measure() throws IOException {
    return Mp3Duration.inSeconds(file()).orElseThrow();
  }

  private Path file() throws IOException {
    return Files.write(directory.resolve("song.mp3"), mp3.toByteArray());
  }

  private void frames(int count, int bitrate) throws IOException {
    for (int index = 0; index < count; index++) {
      mp3.write(frame(bitrate));
    }
  }

  /** A silent frame: MPEG 1, layer III, 44.1 kHz, stereo. */
  private static byte[] frame(int bitrate) {
    int kbps = switch (bitrate) {
      case KBPS_32 -> 32;
      case KBPS_128 -> 128;
      default -> 320;
    };
    byte[] frame = new byte[144 * kbps * 1000 / 44100];
    frame[0] = (byte) 0xFF;
    frame[1] = (byte) 0xFB;
    frame[2] = (byte) (bitrate << 4);
    return frame;
  }
}
