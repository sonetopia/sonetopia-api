package com.sonetopia.service;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/** The audio file types the library stores, by file extension. */
public final class AudioFormats {

  public static final String M4A = "audio/mp4";
  public static final String MP3 = "audio/mpeg";

  private static final Map<String, String> MIME_TYPES = Map.of(
    "m4a", M4A,
    "mp3", MP3,
    "wav", "audio/wav",
    "ogg", "audio/ogg"
  );

  private AudioFormats() {}

  public static boolean isAudioFile(Path file) {
    return MIME_TYPES.containsKey(extension(file));
  }

  public static String mimeTypeFor(Path file) {
    return MIME_TYPES.getOrDefault(extension(file), "application/octet-stream");
  }

  private static String extension(Path file) {
    String filename = file.getFileName().toString();
    return filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
  }
}
