package com.sonetopia.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import com.sonetopia.entity.Audio;
import com.sonetopia.repository.AudioRepository;
import com.sonetopia.service.AudioFormats;
import com.sonetopia.service.AudioMetadataService;
import com.sonetopia.service.AudioService;
import com.sonetopia.service.LocalAudioStorageService;
import com.sonetopia.service.SourceUrls;
import com.sonetopia.service.YtDlpService;

/**
 * Replaces the MP3s of audios imported from YouTube with the original M4A. The original is fetched again
 * rather than converted from the MP3, so nothing is compressed twice. Audios that are already M4A and files
 * people uploaded themselves are left alone, so it is safe to run more than once.
 */
@Component
public class ReformatAudioRunner implements ApplicationRunner {

  public static final String REFORMAT_OPTION = "reformat-audio";
  public static final String DRY_RUN_OPTION = "dry-run";
  /** A row of failures means YouTube refuses this server; asking on only makes that worse. */
  static final int MAX_FAILURES_IN_A_ROW = 5;
  private static final int MAX_DURATION_DIFFERENCE_SECONDS = 3;

  private final AudioRepository audioRepository;
  private final AudioService audioService;
  private final AudioMetadataService metadataService;
  private final LocalAudioStorageService storageService;
  private final YtDlpService ytDlpService;

  public ReformatAudioRunner(
      AudioRepository audioRepository,
      AudioService audioService,
      AudioMetadataService metadataService,
      LocalAudioStorageService storageService,
      YtDlpService ytDlpService
  ) {
    this.audioRepository = audioRepository;
    this.audioService = audioService;
    this.metadataService = metadataService;
    this.storageService = storageService;
    this.ytDlpService = ytDlpService;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!args.containsOption(REFORMAT_OPTION)) {
      return;
    }

    boolean dryRun = args.containsOption(DRY_RUN_OPTION);
    String prefix = dryRun ? "[dry run] " : "";
    long limit = InviteWaitlistRunner.readLimit(args);

    List<Audio> audios = audioRepository.findBySourceUrlStartingWithAndMimeTypeNotOrderByCreatedAtAsc(
      SourceUrls.YOUTUBE_WATCH_URL,
      AudioFormats.M4A
    );
    System.out.println(prefix + "Found " + audios.size() + " audio(s) from YouTube that are not M4A yet, "
        + megabytes(audios.stream().mapToLong(Audio::getFileSize).sum()) + " in total.");

    int replaced = 0;
    int kept = 0;
    int failed = 0;
    int failuresInARow = 0;
    long savedBytes = 0;

    for (Audio audio : audios.stream().limit(limit).toList()) {
      String label = "'" + audio.getTitle() + "' (" + audio.getId() + ")";
      if (dryRun) {
        System.out.println("  would fetch " + label + ", now " + megabytes(audio.getFileSize()));
        continue;
      }

      try {
        long newSize = replaceWithOriginal(audio);
        failuresInARow = 0;
        if (newSize < 0) {
          kept++;
          System.out.println("  - kept " + label + ": the original is not smaller");
          continue;
        }
        replaced++;
        savedBytes += audio.getFileSize() - newSize;
        System.out.println("  + " + label + ": " + megabytes(audio.getFileSize()) + " -> " + megabytes(newSize));
      } catch (IOException | RuntimeException exception) {
        failed++;
        failuresInARow++;
        System.out.println("  ! kept " + label + ": " + exception.getMessage());
        if (failuresInARow == MAX_FAILURES_IN_A_ROW) {
          System.out.println("Stopping: " + MAX_FAILURES_IN_A_ROW + " failures in a row. Check yt-dlp and its cookies, then run this again.");
          break;
        }
      }
    }

    System.out.println(prefix + "Done. Replaced " + replaced + " (saved " + megabytes(savedBytes) + "), kept " + kept
        + ", failed " + failed + ". You can stop the app with Ctrl+C.");
  }

  /** Returns the size of the new file, or -1 when the stored file is already as small as the original. */
  private long replaceWithOriginal(Audio audio) throws IOException {
    UUID userId = audio.getUser().getId();
    UUID tempId = UUID.randomUUID();
    Path tempDirectory = storageService.createTempAudioDirectory(userId, tempId);

    try {
      Path original = ytDlpService.download(audio.getSourceUrl(), tempDirectory, false);
      if (!AudioFormats.M4A.equals(AudioFormats.mimeTypeFor(original))) {
        throw new IOException("the download is not an M4A file");
      }
      // The link may lead to something else by now, or the download may be cut short.
      int duration = metadataService.getDurationInSeconds(original);
      if (audio.getDuration() != null && Math.abs(duration - audio.getDuration()) > MAX_DURATION_DIFFERENCE_SECONDS) {
        throw new IOException("the download lasts " + duration + "s instead of " + audio.getDuration() + "s");
      }
      long size = Files.size(original);
      if (size >= audio.getFileSize()) {
        return -1;
      }

      String oldKey = audio.getStorageKey();
      String newKey = storageService.moveIntoLibrary(userId, audio.getId(), original);
      boolean replaced = false;
      try {
        replaced = audioService.replaceFile(audio.getId(), oldKey, newKey);
      } finally {
        // The old file only goes once the database points at the new one.
        storageService.delete(replaced ? oldKey : newKey);
      }
      if (!replaced) {
        throw new IOException("it was changed or deleted in the meantime");
      }
      return size;
    } finally {
      storageService.deleteTempDirectory(userId, tempId);
    }
  }

  private static String megabytes(long bytes) {
    return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
  }
}
