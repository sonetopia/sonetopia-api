package com.sonetopia.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import com.sonetopia.entity.Audio;
import com.sonetopia.repository.AudioRepository;
import com.sonetopia.service.AudioMetadataService;
import com.sonetopia.service.LocalAudioStorageService;

/**
 * Corrects MP3s stored before their length was measured frame by frame: writes it into files that leave
 * players guessing, and stores it when the library has it wrong. Audios that are fine are left alone, so it
 * is safe to run more than once.
 */
@Component
public class FixMp3DurationsRunner implements ApplicationRunner {

  public static final String FIX_OPTION = "fix-mp3-durations";
  public static final String DRY_RUN_OPTION = "dry-run";

  private final AudioRepository audioRepository;
  private final LocalAudioStorageService storageService;
  private final AudioMetadataService metadataService;

  public FixMp3DurationsRunner(
      AudioRepository audioRepository,
      LocalAudioStorageService storageService,
      AudioMetadataService metadataService
  ) {
    this.audioRepository = audioRepository;
    this.storageService = storageService;
    this.metadataService = metadataService;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!args.containsOption(FIX_OPTION)) {
      return;
    }

    boolean dryRun = args.containsOption(DRY_RUN_OPTION);
    String prefix = dryRun ? "[dry run] " : "";
    long limit = InviteWaitlistRunner.readLimit(args);

    List<Audio> audios = audioRepository.findByStorageKeyEndingWithOrderByCreatedAtAsc(".mp3");
    System.out.println(prefix + "Checking " + audios.size() + " MP3(s)...");

    int files = 0;
    int lengths = 0;
    int failed = 0;

    for (Audio audio : audios) {
      if (files + lengths >= limit) {
        break;
      }

      String label = "'" + audio.getTitle() + "' (" + audio.getId() + ")";
      try {
        Path file = storageService.resolveStorageKey(audio.getStorageKey());
        if (!Files.isRegularFile(file)) {
          throw new IOException("file not found");
        }

        int duration = metadataService.getDurationInSeconds(file);
        boolean isWrong = audio.getDuration() == null || audio.getDuration() != duration;
        boolean isMissing = dryRun ? metadataService.isDurationMissing(file) : metadataService.writeMissingDuration(file);
        if (!isMissing && !isWrong) {
          continue;
        }

        if (isWrong && !dryRun) {
          audioRepository.updateDuration(audio.getId(), duration);
        }
        if (isMissing) {
          files++;
        } else {
          lengths++;
        }
        System.out.println("  " + (isMissing ? "+ " : "~ ") + label + ": "
            + (isWrong ? time(audio.getDuration()) + " -> " : "") + time(duration));
      } catch (IOException | RuntimeException exception) {
        failed++;
        System.out.println("  ! kept " + label + ": " + exception.getMessage());
      }
    }

    System.out.println(prefix + "Done. " + (dryRun ? "Would write" : "Wrote") + " the length into " + files + " file(s) and "
        + (dryRun ? "correct " : "corrected ") + lengths + " more in the database, failed " + failed
        + ". You can stop the app with Ctrl+C.");
  }

  private static String time(Integer seconds) {
    return seconds == null ? "unknown" : seconds / 60 + ":" + String.format("%02d", seconds % 60);
  }
}
