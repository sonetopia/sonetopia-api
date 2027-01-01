package com.sonetopia.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.model.ErrorCode;
import com.sonetopia.entity.Playlist;
import com.sonetopia.entity.PlaylistImport;
import com.sonetopia.entity.PlaylistImportItem;
import com.sonetopia.entity.PlaylistImportItem.Status;
import com.sonetopia.entity.User;
import com.sonetopia.model.LibrarySong;
import com.sonetopia.model.PlaylistImportResponse;
import com.sonetopia.model.PlaylistPreviewRequest;
import com.sonetopia.model.PlaylistPreviewResponse;
import com.sonetopia.model.PlaylistSong;
import com.sonetopia.model.PlaylistSource;
import com.sonetopia.model.SearchSource;
import com.sonetopia.model.StartPlaylistImportRequest;
import com.sonetopia.model.StorageUsageResponse;
import com.sonetopia.repository.AudioRepository;
import com.sonetopia.repository.PlaylistImportItemRepository;
import com.sonetopia.repository.PlaylistImportRepository;
import com.sonetopia.repository.PlaylistRepository;

import lombok.RequiredArgsConstructor;

/** Lists playlists of other services and keeps the queue that {@link PlaylistImportWorker} works through. */
@Service
@RequiredArgsConstructor
public class PlaylistImportService {

  static final int MAX_LISTED = 200;

  // YouTube's AAC takes about 16,200 bytes per second. Rounded up, so that what fits here also fits later.
  private static final long BYTES_PER_SECOND = 17_000;
  private static final long COVER_BYTES = 200_000;

  private final PlaylistImportRepository importRepository;
  private final PlaylistImportItemRepository itemRepository;
  private final PlaylistRepository playlistRepository;
  private final AudioRepository audioRepository;
  private final StorageQuotaService storageQuotaService;
  private final ValidationService validationService;
  private final YtDlpService ytDlpService;
  private final SpotifyReader spotifyReader;
  private final YouTubePause youTubePause;

  /** Null when the setting is there but empty, which would keep the app from starting with an int. */
  @Value("${spring.playlist-import.max-songs:0}")
  private Integer configuredMaxSongs;

  public PlaylistPreviewResponse preview(PlaylistPreviewRequest request, User user) {
    validationService.validate(request);
    PlaylistLinks.PlaylistLink link = PlaylistLinks.parse(request.getUrl())
      .orElseThrow(() -> new ApiException(ErrorCode.INVALID_PLAYLIST_LINK, HttpStatus.BAD_REQUEST, "That is not a link to a playlist"));

    String title;
    boolean truncated;
    List<PlaylistSong> listed;
    if (link.source() == PlaylistSource.SPOTIFY) {
      SpotifyReader.SpotifyPlaylist playlist = spotifyReader.read(link.id());
      title = playlist.title();
      truncated = playlist.truncated();
      listed = playlist.songs();
    } else {
      YtDlpService.ListedPlaylist playlist = ytDlpService.listPlaylist(link.id(), MAX_LISTED);
      title = playlist.title();
      truncated = playlist.total() > MAX_LISTED;
      listed = playlist.songs().stream().map(song -> PlaylistSong.builder()
        .title(shorten(song.getTitle()))
        .author(shorten(song.getUploader()))
        .duration(song.getDuration())
        .url(SourceUrls.canonicalize(song.getUrl()))
        .build()).toList();
    }
    if (listed.isEmpty()) {
      throw new ApiException(ErrorCode.PLAYLIST_EMPTY, HttpStatus.UNPROCESSABLE_CONTENT, "This playlist has no songs to import");
    }

    List<LibrarySong> library = audioRepository.findLibrarySongs(user);
    List<PlaylistSong> songs = new ArrayList<>();
    Set<Object> seen = new HashSet<>();
    for (PlaylistSong song : listed) {
      Optional<UUID> ownCopy = ownCopy(song, library);
      boolean inLibrary = ownCopy.isPresent();
      // The same song twice would only be in the playlist once anyway.
      Object identity = inLibrary ? ownCopy.get() : song.getUrl();
      if (identity != null && !seen.add(identity)) {
        continue;
      }
      songs.add(song.toBuilder()
        .inLibrary(inLibrary)
        .estimatedBytes(inLibrary ? 0 : estimatedBytes(song.getDuration()))
        .build());
    }

    return PlaylistPreviewResponse.builder()
      .source(link.source())
      .title(title == null || title.isBlank() ? "Imported playlist" : shorten(title))
      .songs(songs)
      .truncated(truncated)
      .maxSongs(maxSongs(configuredMaxSongs))
      .build();
  }

  /** Creates the playlist, still empty, and queues its songs. */
  @Transactional
  public PlaylistImportResponse start(StartPlaylistImportRequest request, User user) {
    validationService.validate(request);
    // What the browser says about being in the library or the size is not trusted.
    List<PlaylistSong> songs = request.getSongs().stream()
      .map(song -> song.toBuilder().url(song.getUrl() == null ? null : canonical(song.getUrl())).build())
      .toList();
    if (request.getSource() == PlaylistSource.YOUTUBE && songs.stream().anyMatch(song -> song.getUrl() == null)) {
      throw new ApiException(ErrorCode.INVALID_IMPORT_SONG, HttpStatus.BAD_REQUEST, "Song has no link");
    }

    List<LibrarySong> library = audioRepository.findLibrarySongs(user);
    List<PlaylistSong> newSongs = songs.stream().filter(song -> ownCopy(song, library).isEmpty()).toList();
    int maxSongs = maxSongs(configuredMaxSongs);
    if (newSongs.size() > maxSongs) {
      throw new ApiException(ErrorCode.TOO_MANY_SONGS, HttpStatus.BAD_REQUEST, "Pick at most " + maxSongs + " new songs");
    }
    if (importRepository.existsByUserAndFinishedAtIsNull(user)) {
      throw alreadyRunning();
    }
    requireRoom(user, newSongs.stream().mapToLong(song -> estimatedBytes(song.getDuration())).sum());

    LocalDateTime now = LocalDateTime.now();
    Playlist playlist = new Playlist();
    playlist.setUser(user);
    playlist.setTitle(request.getTitle().strip());
    playlist.setCreatedAt(now);
    playlist.setUpdatedAt(now);
    playlistRepository.save(playlist);

    PlaylistImport playlistImport = new PlaylistImport();
    playlistImport.setUser(user);
    playlistImport.setPlaylist(playlist);
    playlistImport.setSource(request.getSource());
    playlistImport.setWithThumbnail(Boolean.TRUE.equals(request.getWithThumbnail()));
    playlistImport.setCreatedAt(now);
    saveRunning(playlistImport);

    List<PlaylistImportItem> items = new ArrayList<>();
    for (PlaylistSong song : songs) {
      PlaylistImportItem item = new PlaylistImportItem();
      item.setPlaylistImport(playlistImport);
      item.setPosition(items.size());
      item.setTitle(song.getTitle());
      item.setAuthor(song.getAuthor());
      item.setDuration(song.getDuration());
      item.setSourceUrl(song.getUrl());
      item.setStatus(Status.QUEUED);
      items.add(item);
    }
    itemRepository.saveAll(items);
    return toResponse(playlistImport, items);
  }

  @Transactional(readOnly = true)
  public List<PlaylistImportResponse> list(User user) {
    List<PlaylistImport> imports = importRepository.findByUserOrderByCreatedAtDesc(user);
    if (imports.isEmpty()) {
      return List.of();
    }
    Map<UUID, List<PlaylistImportItem>> items = itemRepository
      .findByPlaylistImport_IdInOrderByPositionAsc(imports.stream().map(PlaylistImport::getId).toList()).stream()
      .collect(Collectors.groupingBy(item -> item.getPlaylistImport().getId()));
    return imports.stream().map(item -> toResponse(item, items.getOrDefault(item.getId(), List.of()))).toList();
  }

  /** Queues the songs that failed once more. */
  @Transactional
  public PlaylistImportResponse retry(UUID importId, User user) {
    PlaylistImport playlistImport = find(importId, user);
    if (playlistImport.getFinishedAt() == null) {
      throw alreadyRunning();
    }
    List<PlaylistImportItem> failed = itemRepository.findByPlaylistImport_IdInOrderByPositionAsc(List.of(importId)).stream()
      .filter(item -> item.getStatus() == Status.FAILED).toList();
    if (failed.isEmpty()) {
      throw new ApiException(ErrorCode.NO_FAILED_SONGS, HttpStatus.BAD_REQUEST, "No song failed");
    }
    if (importRepository.existsByUserAndFinishedAtIsNull(user)) {
      throw alreadyRunning();
    }
    requireRoom(user, failed.stream().mapToLong(item -> estimatedBytes(item.getDuration())).sum());

    playlistImport.setFinishedAt(null);
    saveRunning(playlistImport);
    failed.forEach(item -> {
      item.setStatus(Status.QUEUED);
      item.setError(null);
    });
    itemRepository.saveAll(failed);
    return toResponse(playlistImport, itemRepository.findByPlaylistImport_IdInOrderByPositionAsc(List.of(importId)));
  }

  /** Stops an import that is running, or clears one that is done. The playlist and its songs stay. */
  @Transactional
  public void delete(UUID importId, User user) {
    importRepository.delete(find(importId, user));
  }

  /** A song whose turn it is, with everything that is needed to work on it outside a transaction. */
  record Job(
      Long itemId, UUID importId, UUID playlistId, User user, PlaylistSource source, boolean withThumbnail,
      String title, String author, Integer duration, String url) {}

  @Transactional
  Optional<Job> takeNext() {
    return itemRepository.findNext(Limit.of(1)).stream().findFirst().map(item -> {
      PlaylistImport playlistImport = item.getPlaylistImport();
      item.setStatus(Status.RUNNING);
      playlistImport.setWorkedAt(LocalDateTime.now());
      return new Job(
        item.getId(), playlistImport.getId(), playlistImport.getPlaylist().getId(), playlistImport.getUser(),
        playlistImport.getSource(), playlistImport.isWithThumbnail(),
        item.getTitle(), item.getAuthor(), item.getDuration(), item.getSourceUrl()
      );
    });
  }

  @Transactional
  void settle(Job job, Status status, String error) {
    itemRepository.updateStatus(job.itemId(), status, error);
    finishIfDone(job.importId());
  }

  /** For a reason that holds for every song that is still waiting. */
  @Transactional
  void failRest(Job job, String error) {
    itemRepository.updateStatus(job.itemId(), Status.FAILED, error);
    itemRepository.updateStatuses(job.importId(), Status.QUEUED, Status.FAILED, error);
    finishIfDone(job.importId());
  }

  /** Puts songs back that failed only because YouTube refused the server. */
  @Transactional
  void requeue(Collection<Job> jobs) {
    for (Job job : jobs) {
      if (itemRepository.updateStatus(job.itemId(), Status.QUEUED, null) == 0) {
        continue;
      }
      importRepository.findById(job.importId()).ifPresent(playlistImport -> {
        // Finished meanwhile, and the user may have started another one: then these stay failed, to be retried by hand.
        if (playlistImport.getFinishedAt() != null) {
          itemRepository.updateStatus(job.itemId(), Status.FAILED, PlaylistImportWorker.NOT_FETCHED);
        }
      });
    }
  }

  Optional<UUID> findInLibrary(Job job, String url) {
    PlaylistSong song = PlaylistSong.builder()
      .title(job.title()).author(job.author()).duration(job.duration()).url(url).build();
    return ownCopy(song, audioRepository.findLibrarySongs(job.user()));
  }

  /** New songs in one import. Without a limit of its own, all that a playlist lists. */
  static int maxSongs(Integer configured) {
    return configured == null || configured <= 0 ? MAX_LISTED : Math.min(configured, MAX_LISTED);
  }

  boolean hasRoomFor(Job job) {
    StorageUsageResponse usage = storageQuotaService.getUsage(job.user());
    return Boolean.TRUE.equals(usage.getUnlimited()) || estimatedBytes(job.duration()) <= usage.getRemainingBytes();
  }

  static long estimatedBytes(Integer duration) {
    return duration == null ? 0 : duration * BYTES_PER_SECOND + COVER_BYTES;
  }

  private void finishIfDone(UUID importId) {
    if (itemRepository.existsByPlaylistImport_IdAndStatusIn(importId, List.of(Status.QUEUED, Status.RUNNING))) {
      return;
    }
    importRepository.findById(importId).ifPresent(playlistImport -> playlistImport.setFinishedAt(LocalDateTime.now()));
  }

  private PlaylistImport find(UUID importId, User user) {
    return importRepository.findByIdAndUser(importId, user)
      .orElseThrow(() -> new ApiException(ErrorCode.IMPORT_NOT_FOUND, HttpStatus.NOT_FOUND, "Import not found"));
  }

  /** The database allows one running import per user, also when two requests arrive at the same time. */
  private void saveRunning(PlaylistImport playlistImport) {
    try {
      importRepository.saveAndFlush(playlistImport);
    } catch (DataIntegrityViolationException exception) {
      throw alreadyRunning();
    }
  }

  private void requireRoom(User user, long bytes) {
    StorageUsageResponse usage = storageQuotaService.getUsage(user);
    if (!Boolean.TRUE.equals(usage.getUnlimited()) && bytes > usage.getRemainingBytes()) {
      throw new ApiException(ErrorCode.STORAGE_QUOTA_EXCEEDED, HttpStatus.INSUFFICIENT_STORAGE, "Storage quota exceeded");
    }
  }

  /** The user's own copy of a song: from the same video, or the same recording from anywhere else. */
  private static Optional<UUID> ownCopy(PlaylistSong song, List<LibrarySong> library) {
    return library.stream()
      .filter(own -> song.getUrl() != null && song.getUrl().equals(own.sourceUrl()))
      .findFirst()
      .or(() -> SongMatcher.identical(song.getTitle(), song.getAuthor(), song.getDuration(), library))
      .map(LibrarySong::id);
  }

  private static String canonical(String url) {
    String canonical = SourceUrls.canonicalize(url);
    if (canonical == null || !canonical.startsWith(SourceUrls.YOUTUBE_WATCH_URL)) {
      throw new ApiException(ErrorCode.INVALID_IMPORT_SONG, HttpStatus.BAD_REQUEST, "Song is not from YouTube");
    }
    return canonical;
  }

  private static String shorten(String text) {
    return text != null && text.length() > 255 ? text.substring(0, 255) : text;
  }

  private static ResponseStatusException alreadyRunning() {
    return new ApiException(ErrorCode.IMPORT_ALREADY_RUNNING, HttpStatus.CONFLICT, "Another playlist is still being imported");
  }

  private PlaylistImportResponse toResponse(PlaylistImport playlistImport, List<PlaylistImportItem> items) {
    boolean finished = playlistImport.getFinishedAt() != null;
    return PlaylistImportResponse.builder()
      .id(playlistImport.getId())
      .playlistId(playlistImport.getPlaylist().getId())
      .playlistTitle(playlistImport.getPlaylist().getTitle())
      .total(items.size())
      .done((int) items.stream().filter(item -> item.getStatus() == Status.DONE).count())
      .finished(finished)
      .paused(!finished && (youTubePause.isActive()
        || playlistImport.getSource() == PlaylistSource.SPOTIFY && youTubePause.isActiveForSearch(SearchSource.YOUTUBE)))
      .failures(items.stream()
        .filter(item -> item.getStatus() == Status.FAILED)
        .map(item -> new PlaylistImportResponse.Failure(item.getTitle(), item.getAuthor(), item.getError()))
        .toList())
      .build();
  }
}
