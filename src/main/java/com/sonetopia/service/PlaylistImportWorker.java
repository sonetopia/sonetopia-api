package com.sonetopia.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.model.ErrorCode;
import com.sonetopia.entity.PlaylistImportItem.Status;
import com.sonetopia.model.CreateAudioFromTempRequest;
import com.sonetopia.model.FetchAudioRequest;
import com.sonetopia.model.FetchedAudioResponse;
import com.sonetopia.model.PlaylistSource;
import com.sonetopia.repository.PlaylistImportItemRepository;
import com.sonetopia.service.PlaylistImportService.Job;

/**
 * Downloads the songs of all playlist imports, one at a time and with a pause in between: YouTube blocks a
 * server that asks for much at once, and then nobody can import anything.
 */
@Component
public class PlaylistImportWorker implements ApplicationRunner, DisposableBean {

  static final String NOT_FOUND = "Not found on YouTube";
  static final String UNAVAILABLE = "Not available on YouTube";
  static final String STORAGE_FULL = "Storage is full";
  static final String NOT_FETCHED = "Could not be downloaded";

  private static final Logger logger = LoggerFactory.getLogger(PlaylistImportWorker.class);
  /** After this many failures in a row it is asked whether YouTube still answers this server at all. */
  private static final int SUSPICIOUS_FAILURES = 3;
  private static final long IDLE_MILLIS = 2000;

  private final PlaylistImportService importService;
  private final PlaylistImportItemRepository itemRepository;
  private final SongMatcher songMatcher;
  private final AudioService audioService;
  private final PlaylistAudioService playlistAudioService;
  private final YtDlpService ytDlpService;
  private final YouTubePause youTubePause;
  private final boolean isEnabled;
  private final long pauseSeconds;

  private final List<Job> failuresInARow = new ArrayList<>();
  /** Songs marked as running that nobody works on: after a restart, and when something failed halfway. */
  private boolean hasLeftovers = true;
  private volatile boolean isStopping;
  private Thread thread;

  public PlaylistImportWorker(
      PlaylistImportService importService,
      PlaylistImportItemRepository itemRepository,
      SongMatcher songMatcher,
      AudioService audioService,
      PlaylistAudioService playlistAudioService,
      YtDlpService ytDlpService,
      YouTubePause youTubePause,
      @Value("${spring.playlist-import.worker-enabled:true}") boolean isEnabled,
      @Value("${spring.yt-dlp.pause-seconds:5}") long pauseSeconds
  ) {
    this.importService = importService;
    this.itemRepository = itemRepository;
    this.songMatcher = songMatcher;
    this.audioService = audioService;
    this.playlistAudioService = playlistAudioService;
    this.ytDlpService = ytDlpService;
    this.youTubePause = youTubePause;
    this.isEnabled = isEnabled;
    this.pauseSeconds = Math.max(0, pauseSeconds);
  }

  @Override
  public void run(ApplicationArguments args) {
    // An admin command (--reformat-audio) starts a second app next to the real one, which works on the queue already.
    // Commands have no dot in their name, settings (--server.port) do.
    boolean isCommand = args.getOptionNames().stream().anyMatch(name -> !name.contains("."));
    if (!isEnabled || isCommand) {
      return;
    }
    thread = Thread.ofPlatform().name("playlist-import").daemon().start(this::work);
  }

  @Override
  public void destroy() throws InterruptedException {
    isStopping = true;
    if (thread != null) {
      thread.interrupt();
      thread.join(5000);
    }
  }

  private void work() {
    try {
      while (!isStopping) {
        Thread.sleep(step());
      }
    } catch (InterruptedException exception) {
      // The app is stopping.
    }
  }

  /** @return how many milliseconds to wait before the next one */
  long step() {
    try {
      if (hasLeftovers) {
        itemRepository.requeueInterrupted();
        hasLeftovers = false;
      }
      return switch (youTubePause.isActive() ? Turn.NOTHING_WAITING : workOnNext()) {
        case NOTHING_WAITING -> IDLE_MILLIS;
        case FROM_LIBRARY -> 0;
        case FROM_YOUTUBE -> ThreadLocalRandom.current().nextLong(pauseSeconds * 1000, pauseSeconds * 2000 + 1);
      };
    } catch (RuntimeException exception) {
      // For example the database being away for a moment, which leaves the song marked as running.
      logger.error("Playlist import failed unexpectedly", exception);
      hasLeftovers = true;
      return IDLE_MILLIS * 5;
    }
  }

  enum Turn { NOTHING_WAITING, FROM_LIBRARY, FROM_YOUTUBE }

  Turn workOnNext() {
    Optional<Job> next = importService.takeNext();
    if (next.isEmpty()) {
      return Turn.NOTHING_WAITING;
    }

    Job job = next.get();
    try {
      Turn turn = importSong(job);
      // A song that was in the library already says nothing about YouTube.
      if (turn == Turn.FROM_YOUTUBE) {
        failuresInARow.clear();
      }
      importService.settle(job, Status.DONE, null);
      return turn;
    } catch (VideoUnavailableException exception) {
      fail(job, UNAVAILABLE);
    } catch (SongNotFoundException exception) {
      // YouTube answered, so this is no sign of being refused.
      failuresInARow.clear();
      importService.settle(job, Status.FAILED, NOT_FOUND);
    } catch (SearchRefusedException exception) {
      // Only songs that have to be looked up wait for this. Those of other imports get their turn meanwhile.
      importService.requeue(List.of(job));
    } catch (Exception exception) {
      if (isStopping) {
        // Stays marked as running, and is queued again when the app starts.
        return Turn.FROM_YOUTUBE;
      }
      if (exception instanceof ResponseStatusException status
          && status.getStatusCode().value() == HttpStatus.INSUFFICIENT_STORAGE.value()) {
        importService.failRest(job, STORAGE_FULL);
        return Turn.FROM_YOUTUBE;
      }
      logger.warn("Could not import '{}' ({}): {}", job.title(), job.url(), exception.getMessage());
      fail(job, NOT_FETCHED);
    }
    return Turn.FROM_YOUTUBE;
  }

  private Turn importSong(Job job) throws Exception {
    String url = job.url();
    Optional<UUID> owned = importService.findInLibrary(job, url);
    boolean isSearched = owned.isEmpty() && url == null;
    if (isSearched) {
      try {
        url = songMatcher.find(job.title(), job.author(), job.duration()).orElseThrow(SongNotFoundException::new);
      } catch (YouTubeRefusedException exception) {
        throw new SearchRefusedException();
      }
      itemRepository.updateSourceUrl(job.itemId(), url);
      owned = importService.findInLibrary(job, url);
    }

    UUID audioId = owned.isPresent() ? owned.get() : download(job, url);
    try {
      playlistAudioService.add(job.playlistId(), audioId, job.user());
    } catch (DataIntegrityViolationException exception) {
      // Two songs of the playlist turned out to be the same one, which is in there already.
      logger.info("'{}' is in playlist {} already", job.title(), job.playlistId());
    } catch (IllegalArgumentException exception) {
      // The playlist was deleted meanwhile, and the import with it. The song stays in the library.
      logger.info("Playlist {} is gone, its import ends here", job.playlistId());
    }
    return isSearched || owned.isEmpty() ? Turn.FROM_YOUTUBE : Turn.FROM_LIBRARY;
  }

  private UUID download(Job job, String url) throws Exception {
    if (!importService.hasRoomFor(job)) {
      throw new ApiException(ErrorCode.STORAGE_QUOTA_EXCEEDED, HttpStatus.INSUFFICIENT_STORAGE, "Storage quota exceeded");
    }

    FetchedAudioResponse fetched = audioService.fetch(new FetchAudioRequest(url, job.withThumbnail()), job.user());
    // Spotify's own names are cleaner than those of a video.
    boolean isSpotify = job.source() == PlaylistSource.SPOTIFY;
    boolean hasTitle = fetched.getTitle() != null && !fetched.getTitle().isBlank() && !fetched.getTitle().equals("Untitled");
    return audioService.createFromTemp(CreateAudioFromTempRequest.builder()
      .tempId(fetched.getTempId())
      .title(isSpotify || !hasTitle ? job.title() : shorten(fetched.getTitle()))
      .type("music")
      .author(isSpotify || fetched.getAuthor() == null ? job.author() : shorten(fetched.getAuthor()))
      .album(shorten(fetched.getAlbum()))
      .year(fetched.getYear())
      .build(), job.user()).getId();
  }

  private void fail(Job job, String error) {
    failuresInARow.add(job);
    if (failuresInARow.size() < SUSPICIOUS_FAILURES || ytDlpService.canReachYouTube()) {
      if (failuresInARow.size() >= SUSPICIOUS_FAILURES) {
        failuresInARow.clear();
      }
      importService.settle(job, Status.FAILED, error);
      return;
    }

    logger.warn("YouTube refuses this server, playlist imports pause for {} minutes", YouTubePause.LENGTH.toMinutes());
    youTubePause.begin();
    importService.requeue(failuresInARow);
    failuresInARow.clear();
  }

  private static String shorten(String text) {
    return text != null && text.length() > 255 ? text.substring(0, 255) : text;
  }

  private static class SongNotFoundException extends RuntimeException {}

  private static class SearchRefusedException extends RuntimeException {}
}
