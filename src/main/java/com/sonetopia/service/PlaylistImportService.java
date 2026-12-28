package com.sonetopia.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.entity.Audio;
import com.sonetopia.entity.Playlist;
import com.sonetopia.entity.PlaylistImport;
import com.sonetopia.entity.PlaylistImportItem;
import com.sonetopia.entity.PlaylistImportItem.Status;
import com.sonetopia.entity.User;
import com.sonetopia.model.PlaylistImportResponse;
import com.sonetopia.model.PlaylistPreviewRequest;
import com.sonetopia.model.PlaylistPreviewResponse;
import com.sonetopia.model.PlaylistSong;
import com.sonetopia.model.PlaylistSource;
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

  /** New songs in one import. A longer one takes the server too long, and hardly fits in the quota. */
  static final int MAX_SONGS = 50;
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
  private final SpotifyPlaylistReader spotifyPlaylistReader;
  private final YouTubePause youTubePause;

  public PlaylistPreviewResponse preview(PlaylistPreviewRequest request, User user) {
    validationService.validate(request);
    PlaylistLinks.PlaylistLink link = PlaylistLinks.parse(request.getUrl())
      .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "That is not a link to a playlist"));

    String title;
    boolean truncated;
    List<PlaylistSong> listed;
    if (link.source() == PlaylistSource.SPOTIFY) {
      SpotifyPlaylistReader.SpotifyPlaylist playlist = spotifyPlaylistReader.read(link.id());
      title = playlist.title();
      truncated = playlist.truncated();
      listed = withLinksOfLibrary(user, playlist.songs());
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
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "This playlist has no songs to import");
    }

    Set<String> owned = ownedUrls(user, listed);
    List<PlaylistSong> songs = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (PlaylistSong song : listed) {
      // The same song twice would only be in the playlist once anyway.
      if (song.getUrl() != null && !seen.add(song.getUrl())) {
        continue;
      }
      boolean inLibrary = song.getUrl() != null && owned.contains(song.getUrl());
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
      .maxSongs(MAX_SONGS)
      .build();
  }

  /**
   * Spotify gives no link to compare with the library. Songs imported from it keep its names though, so those that are
   * there already are recognised by them, for example when a long playlist is imported in two goes.
   */
  private List<PlaylistSong> withLinksOfLibrary(User user, List<PlaylistSong> songs) {
    Map<List<String>, String> urls = new HashMap<>();
    audioRepository.findByUserAndTitleInAndSourceUrlStartingWith(
      user, songs.stream().map(PlaylistSong::getTitle).toList(), SourceUrls.YOUTUBE_WATCH_URL
    ).forEach(audio -> urls.put(Arrays.asList(audio.getTitle(), audio.getAuthor()), audio.getSourceUrl()));
    return songs.stream()
      .map(song -> song.toBuilder().url(urls.get(Arrays.asList(song.getTitle(), song.getAuthor()))).build())
      .toList();
  }

  /** Creates the playlist, still empty, and queues its songs. */
  @Transactional
  public PlaylistImportResponse start(StartPlaylistImportRequest request, User user) {
    validationService.validate(request);
    // What the browser says about a song is not trusted: the link decides whether it is in the library.
    List<PlaylistSong> songs = request.getSongs().stream()
      .map(song -> song.toBuilder().url(song.getUrl() == null ? null : canonical(song.getUrl())).build())
      .toList();
    if (request.getSource() == PlaylistSource.YOUTUBE && songs.stream().anyMatch(song -> song.getUrl() == null)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Song has no link");
    }

    Set<String> owned = ownedUrls(user, songs);
    List<PlaylistSong> newSongs = songs.stream()
      .filter(song -> song.getUrl() == null || !owned.contains(song.getUrl())).toList();
    if (newSongs.size() > MAX_SONGS) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pick at most " + MAX_SONGS + " new songs");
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
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No song failed");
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

  Optional<UUID> findInLibrary(User user, String url) {
    return audioRepository.findByUserAndSourceUrlIn(user, List.of(url)).stream().findFirst().map(Audio::getId);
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
      .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Import not found"));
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
      throw new ResponseStatusException(HttpStatus.INSUFFICIENT_STORAGE, "Storage quota exceeded");
    }
  }

  private Set<String> ownedUrls(User user, List<PlaylistSong> songs) {
    List<String> urls = songs.stream().map(PlaylistSong::getUrl).filter(url -> url != null).toList();
    if (urls.isEmpty()) {
      return Set.of();
    }
    return audioRepository.findByUserAndSourceUrlIn(user, urls).stream().map(Audio::getSourceUrl).collect(Collectors.toSet());
  }

  private static String canonical(String url) {
    String canonical = SourceUrls.canonicalize(url);
    if (canonical == null || !canonical.startsWith(SourceUrls.YOUTUBE_WATCH_URL)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Song is not from YouTube");
    }
    return canonical;
  }

  private static String shorten(String text) {
    return text != null && text.length() > 255 ? text.substring(0, 255) : text;
  }

  private static ResponseStatusException alreadyRunning() {
    return new ResponseStatusException(HttpStatus.CONFLICT, "Another playlist is still being imported");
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
      .paused(!finished && youTubePause.isActive())
      .failures(items.stream()
        .filter(item -> item.getStatus() == Status.FAILED)
        .map(item -> new PlaylistImportResponse.Failure(item.getTitle(), item.getAuthor(), item.getError()))
        .toList())
      .build();
  }
}
