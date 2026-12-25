package com.sonetopia.service;

import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.OptionalDouble;

/**
 * Measures how long an MP3 plays by adding up its frames. Tag readers and browsers only look at the start:
 * when a file with a variable bitrate does not say there how many frames it has, they guess from the first
 * ones, and can be off by minutes. Such a file can be given the frame that says it.
 */
final class Mp3Duration {

  private static final int[] BITRATES_V1 = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
  private static final int[] BITRATES_V2 = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
  private static final int[] SAMPLE_RATES_V1 = {44100, 48000, 32000};
  /** The bits that every frame of one file has in common: sync, version, layer and sample rate. */
  private static final int SAME_IN_EVERY_FRAME = 0xFFFE0C00;
  private static final int XING = 0x58696E67;
  private static final int INFO = 0x496E666F;
  private static final int VBRI = 0x56425249;
  private static final int ID3 = 0x494433;

  private final RandomAccessFile file;
  private final long size;
  private final byte[] window = new byte[64 * 1024];
  private long windowStart;
  private int windowLength;

  /** The header and the place of the first frame. */
  private int first;
  private long start;
  private long end;
  private long frames;
  private int bitrate = -1;
  private boolean isVariable;
  /** Whether the first frame says how many there are. */
  private boolean isDescribed;

  private Mp3Duration(RandomAccessFile file) throws IOException {
    this.file = file;
    this.size = file.length();
    forEachFrame((position, header) -> {
      end = position + frameLength(header);
      if (first == 0) {
        first = header;
        start = position;
        isDescribed = isDescription(position, header);
        if (isDescribed) {
          return;
        }
      }
      int current = header >>> 12 & 15;
      isVariable |= bitrate >= 0 && bitrate != current;
      bitrate = current;
      frames++;
    });
  }

  /** The length in seconds, or empty when the file has no MP3 frames that can be read. */
  static OptionalDouble inSeconds(Path path) throws IOException {
    try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
      Mp3Duration mp3 = new Mp3Duration(file);
      return mp3.frames == 0
        ? OptionalDouble.empty()
        : OptionalDouble.of(mp3.frames * (double) samplesPerFrame(mp3.first) / sampleRate(mp3.first));
    }
  }

  /** Whether players have to guess how long this file is. */
  static boolean isMissingIn(Path path) throws IOException {
    try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
      return new Mp3Duration(file).isMissing();
    }
  }

  /**
   * Adds the frame that says how long the file is, when players have to guess it. Everything else in the
   * file, tags and audio, stays as it is. Returns whether the file was changed; it is only replaced once the
   * new one is complete.
   */
  static boolean writeInto(Path path) throws IOException {
    Path target = path.resolveSibling(path.getFileName() + ".part");
    try {
      try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
        Mp3Duration mp3 = new Mp3Duration(file);
        if (!mp3.isMissing()) {
          return false;
        }
        mp3.copyWithDescription(path, target);
        mp3.requireSameAudio(target);
      }
      Files.move(target, path, StandardCopyOption.REPLACE_EXISTING);
      return true;
    } finally {
      Files.deleteIfExists(target);
    }
  }

  private boolean isMissing() {
    return isVariable && !isDescribed;
  }

  private void copyWithDescription(Path source, Path target) throws IOException {
    byte[] description = description();
    try (var input = Files.newInputStream(source); OutputStream output = Files.newOutputStream(target)) {
      long left = start;
      byte[] buffer = new byte[64 * 1024];
      while (left > 0) {
        int read = input.read(buffer, 0, (int) Math.min(buffer.length, left));
        if (read < 0) {
          throw new EOFException("The file became shorter while it was read");
        }
        output.write(buffer, 0, read);
        left -= read;
      }
      output.write(description);
      input.transferTo(output);
    }
  }

  private void requireSameAudio(Path copy) throws IOException {
    try (RandomAccessFile file = new RandomAccessFile(copy.toFile(), "r")) {
      Mp3Duration written = new Mp3Duration(file);
      if (!written.isDescribed || written.frames != frames || written.start != start
          || written.size != size + frameLength(written.first)) {
        throw new IOException("The copy with the length in it is not the same audio");
      }
    }
  }

  /** A silent frame that says how many frames follow, and where in the file each percent of the time is. */
  private byte[] description() throws IOException {
    // 64 kbit/s, which has room for the table at every sample rate; no padding and no checksum.
    int header = first & ~0xF200 | (isVersion1(first) ? 5 : 8) << 12 | 0x10000;
    byte[] frame = new byte[frameLength(header)];
    long bytes = end - start + frame.length;
    ByteBuffer.wrap(frame)
      .putInt(header)
      .position(4 + sideInfoLength(header))
      .put("Xing".getBytes(StandardCharsets.US_ASCII))
      // which of the fields are there: frames, bytes and the table
      .putInt(0b111)
      .putInt((int) frames)
      .putInt((int) bytes)
      .put(placesOfPercents(frame.length, bytes));
    return frame;
  }

  /** For every percent of the time, how far into the bytes it is, in 256ths. */
  private byte[] placesOfPercents(int added, long bytes) throws IOException {
    byte[] places = new byte[100];
    long[] seen = {0, 0};
    forEachFrame((position, header) -> {
      long index = seen[0]++;
      while (seen[1] < 100 && seen[1] * frames / 100 <= index) {
        places[(int) seen[1]++] = (byte) Math.min(255, (position - start + added) * 256 / bytes);
      }
    });
    return places;
  }

  private void forEachFrame(FrameReader reader) throws IOException {
    long position = afterTags();
    int known = 0;
    boolean follows = false;

    while (position + 4 <= size) {
      int header = intAt(position);
      int length = frameLength(header);
      // Bytes that only look like a frame are not followed by another one.
      if (length > 0 && (known == 0 || isSameKind(header, known)) && (follows || isFollowed(position, header, length))) {
        known = header;
        reader.read(position, header);
        position += length;
        follows = true;
      } else {
        position++;
        follows = false;
      }
    }
  }

  private interface FrameReader {
    void read(long position, int header) throws IOException;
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
    if (position + 4 + 32 + 4 > size) {
      return false;
    }
    int name = intAt(position + 4 + sideInfoLength(header));
    return name == XING || name == INFO || intAt(position + 4 + 32) == VBRI;
  }

  /** The bytes between the header of a frame and its audio. */
  private static int sideInfoLength(int header) {
    boolean isMono = (header >>> 6 & 3) == 3;
    return isVersion1(header) ? (isMono ? 17 : 32) : (isMono ? 9 : 17);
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
