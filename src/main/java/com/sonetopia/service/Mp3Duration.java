package com.sonetopia.service;

import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.OptionalDouble;

/**
 * Measures how long an MP3 plays by adding up its frames. A tag reader only looks at the start: when a file
 * with a variable bitrate does not say there how many frames it has, it guesses from the first one, and can
 * be off by minutes.
 */
final class Mp3Duration {

  private static final int[] BITRATES_V1 = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
  private static final int[] BITRATES_V2 = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
  private static final int[] SAMPLE_RATES_V1 = {44100, 48000, 32000};
  /** The bits that every frame of one file has in common: sync, version, layer and sample rate. */
  private static final int SAME_IN_EVERY_FRAME = 0xFFFE0C00;
  private static final int XING = 0x58696E67;
  private static final int INFO = 0x496E666F;
  private static final int ID3 = 0x494433;

  private final RandomAccessFile file;
  private final long size;
  private final byte[] window = new byte[64 * 1024];
  private long windowStart;
  private int windowLength;

  private Mp3Duration(RandomAccessFile file) throws IOException {
    this.file = file;
    this.size = file.length();
  }

  /** The length in seconds, or empty when the file has no MP3 frames that can be read. */
  static OptionalDouble inSeconds(Path path) throws IOException {
    try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
      return new Mp3Duration(file).measure();
    }
  }

  private OptionalDouble measure() throws IOException {
    long position = afterTags();
    int first = 0;
    long frames = 0;
    boolean follows = false;

    while (position + 4 <= size) {
      int header = intAt(position);
      int length = frameLength(header);
      // Bytes that only look like a frame are not followed by another one.
      if (length > 0 && (first == 0 || isSameKind(header, first)) && (follows || isFollowed(position, header, length))) {
        if (first == 0) {
          first = header;
        }
        if (frames > 0 || !isDescription(position, header)) {
          frames++;
        }
        position += length;
        follows = true;
      } else {
        position++;
        follows = false;
      }
    }

    if (frames == 0) {
      return OptionalDouble.empty();
    }
    return OptionalDouble.of(frames * (double) samplesPerFrame(first) / sampleRate(first));
  }

  /** Where the audio starts. Tags are skipped as a whole, because a cover in them can look like frames. */
  private long afterTags() throws IOException {
    long position = 0;
    while (position + 10 <= size && intAt(position) >>> 8 == ID3) {
      int length = intAt(position + 6);
      boolean hasFooter = (intAt(position + 2) & 0x10) != 0;
      position += 10 + (hasFooter ? 10 : 0)
        + ((length >>> 24 & 0x7F) << 21 | (length >>> 16 & 0x7F) << 14 | (length >>> 8 & 0x7F) << 7 | length & 0x7F);
    }
    return position;
  }

  private boolean isFollowed(long position, int header, int length) throws IOException {
    long next = position + length;
    return next == size || next + 4 <= size && isSameKind(intAt(next), header);
  }

  /** Whether this is the silent first frame that encoders use to describe the file. */
  private boolean isDescription(long position, int header) throws IOException {
    boolean isMono = (header >>> 6 & 3) == 3;
    int sideInfo = isVersion1(header) ? (isMono ? 17 : 32) : (isMono ? 9 : 17);
    if (position + 4 + sideInfo + 4 > size) {
      return false;
    }
    int name = intAt(position + 4 + sideInfo);
    return name == XING || name == INFO;
  }

  private static boolean isSameKind(int header, int other) {
    return (header & SAME_IN_EVERY_FRAME) == (other & SAME_IN_EVERY_FRAME);
  }

  /** The bytes a frame takes, or 0 when this is not the header of a layer III frame. */
  private static int frameLength(int header) {
    boolean isSync = header >>> 21 == 0x7FF;
    boolean isKnownVersion = (header >>> 19 & 3) != 1;
    boolean isLayer3 = (header >>> 17 & 3) == 1;
    int bitrate = header >>> 12 & 15;
    if (!isSync || !isKnownVersion || !isLayer3 || bitrate == 0 || bitrate == 15 || (header >>> 10 & 3) == 3) {
      return 0;
    }
    int bitsPerSecond = (isVersion1(header) ? BITRATES_V1 : BITRATES_V2)[bitrate] * 1000;
    int padding = header >>> 9 & 1;
    return samplesPerFrame(header) / 8 * bitsPerSecond / sampleRate(header) + padding;
  }

  private static boolean isVersion1(int header) {
    return (header >>> 19 & 3) == 3;
  }

  private static int samplesPerFrame(int header) {
    return isVersion1(header) ? 1152 : 576;
  }

  private static int sampleRate(int header) {
    int rate = SAMPLE_RATES_V1[header >>> 10 & 3];
    return switch (header >>> 19 & 3) {
      case 3 -> rate;
      case 2 -> rate / 2;
      default -> rate / 4;
    };
  }

  private int intAt(long position) throws IOException {
    if (position < windowStart || position + 4 > windowStart + windowLength) {
      fill(position);
    }
    int index = (int) (position - windowStart);
    return (window[index] & 0xFF) << 24 | (window[index + 1] & 0xFF) << 16
      | (window[index + 2] & 0xFF) << 8 | window[index + 3] & 0xFF;
  }

  private void fill(long position) throws IOException {
    file.seek(position);
    windowStart = position;
    windowLength = 0;
    while (windowLength < 4) {
      int read = file.read(window, windowLength, window.length - windowLength);
      if (read < 0) {
        throw new EOFException("The file became shorter while it was read");
      }
      windowLength += read;
    }
  }
}
