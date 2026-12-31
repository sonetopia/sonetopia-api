package com.sonetopia.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.entity.Audio;
import com.sonetopia.entity.PlaylistAudio;
import com.sonetopia.entity.PlaylistImportItem.Status;
import com.sonetopia.entity.User;
import com.sonetopia.model.PlaylistImportResponse;
import com.sonetopia.model.PlaylistPreviewRequest;
import com.sonetopia.model.PlaylistPreviewResponse;
import com.sonetopia.model.PlaylistSong;
import com.sonetopia.model.PlaylistSource;
import com.sonetopia.model.SearchResultResponse;
import com.sonetopia.model.SearchSource;
import com.sonetopia.model.StartPlaylistImportRequest;
import com.sonetopia.repository.AudioRepository;
import com.sonetopia.repository.PlaylistAudioRepository;
import com.sonetopia.repository.PlaylistImportItemRepository;
import com.sonetopia.repository.PlaylistImportRepository;
import com.sonetopia.repository.PlaylistRepository;
import com.sonetopia.repository.UserRepository;

/** The queue from start to finish, with a yt-dlp that hands out the same short file for every link. */
@SpringBootTest
class PlaylistImportTest {

  /** What the test profile allows: 1 GiB. */
  private static final long QUOTA = 1_073_741_824L;

  @Autowired private PlaylistImportService importService;
  @Autowired private SongMatcher songMatcher;
  @Autowired private AudioService audioService;
  @Autowired private PlaylistAudioService playlistAudioService;
  @Autowired private PlaylistService playlistService;
  @Autowired private YouTubePause youTubePause;
  @Autowired private PlaylistImportRepository importRepository;
  @Autowired private PlaylistImportItemRepository itemRepository;
  @Autowired private PlaylistRepository playlistRepository;
  @Autowired private PlaylistAudioRepository playlistAudioRepository;
  @Autowired private AudioRepository audioRepository;
  @Autowired private UserRepository userRepository;

  @MockitoBean private YtDlpService ytDlpService;
  @MockitoBean private SpotifyPlaylistReader spotifyPlaylistReader;
  @MockitoBean private GithubOAuthClient githubOAuthClient;

  private PlaylistImportWorker worker;
  private User user;

  @BeforeEach
  void setUp() throws Exception {
    cleanUp();
    user = createUser("importer");
    // A new one each time: it remembers failures in a row.
    worker = new PlaylistImportWorker(importService, itemRepository, songMatcher, audioService, playlistAudioService,
      ytDlpService, youTubePause, false, 0);
    when(ytDlpService.canReachYouTube()).thenReturn(true);
    when(ytDlpService.download(anyString(), any(), anyBoolean())).thenAnswer(call -> copyTone(call.getArgument(1)));
  }

  @AfterEach
  void cleanUp() {
    youTubePause.end();
    importRepository.deleteAll();
    playlistAudioRepository.deleteAll();
    audioRepository.deleteAll();
    playlistRepository.deleteAll();
    userRepository.deleteAll();
  }

  @Test
  void previewEstimatesSizesAndKnowsWhatIsInTheLibrary() {
    ownSong(user, "bbbbbbbbbbb");
    when(ytDlpService.listPlaylist("PLabc_-12345", 200)).thenReturn(new YtDlpService.ListedPlaylist("Mix", 250, List.of(
      listed("aaaaaaaaaaa", 200), listed("bbbbbbbbbbb", 100), listed("aaaaaaaaaaa", 200)
    )));

    PlaylistPreviewResponse preview = importService.preview(
      new PlaylistPreviewRequest("https://music.youtube.com/playlist?list=PLabc_-12345"), user);

    assertEquals("Mix", preview.getTitle());
    assertTrue(preview.isTruncated());
    assertEquals(50, preview.getMaxSongs());
    assertEquals(2, preview.getSongs().size(), "the same song twice is listed once");
    assertEquals(3_600_000L, preview.getSongs().get(0).getEstimatedBytes());
    assertFalse(preview.getSongs().get(0).getInLibrary());
    assertTrue(preview.getSongs().get(1).getInLibrary());
    assertEquals(0L, preview.getSongs().get(1).getEstimatedBytes());
  }

  @Test
  void previewRefusesALinkToASong() {
    assertStatus(HttpStatus.BAD_REQUEST, () -> importService.preview(
      new PlaylistPreviewRequest("https://www.youtube.com/watch?v=aaaaaaaaaaa&list=PLabc"), user));
  }

  @Test
  void importsSongsInOrderAndReusesTheLibrary() throws Exception {
    Audio owned = ownSong(user, "bbbbbbbbbbb");
    PlaylistImportResponse started = importService.start(youtube(song("aaaaaaaaaaa"), song("bbbbbbbbbbb"), song("ccccccccccc")), user);
    assertEquals(3, started.getTotal());
    assertFalse(started.isFinished());

    assertEquals(3, workThroughQueue());

    PlaylistImportResponse result = onlyImport(user);
    assertTrue(result.isFinished());
    assertEquals(3, result.getDone());
    List<PlaylistAudio> songs = playlistAudioRepository.findByPlaylist_IdOrderByPositionAsc(started.getPlaylistId());
    assertEquals(3, songs.size());
    assertEquals(owned.getId(), songs.get(1).getAudio().getId());
    assertEquals(SourceUrls.YOUTUBE_WATCH_URL + "aaaaaaaaaaa", audioRepository.findById(songs.get(0).getAudio().getId()).orElseThrow().getSourceUrl());
    verify(ytDlpService, never()).download(contains("bbbbbbbbbbb"), any(), anyBoolean());
    assertTrue(userRepository.findById(user.getId()).orElseThrow().getStorageUsed() > 0);
  }

  @Test
  void looksUpSpotifySongsAndKeepsSpotifysNames() {
    when(ytDlpService.search(eq(SearchSource.YOUTUBE), eq("Daylight Joji"), anyInt())).thenReturn(List.of(
      SearchResultResponse.builder().title("Daylight").uploader("Joji").duration(164).url("https://www.youtube.com/watch?v=ddddddddddd").build()));
    when(ytDlpService.search(eq(SearchSource.YOUTUBE), eq("Unknown Nobody"), anyInt())).thenReturn(List.of());

    importService.start(request(PlaylistSource.SPOTIFY,
      PlaylistSong.builder().title("Daylight").author("Joji, Diplo").duration(164).build(),
      PlaylistSong.builder().title("Unknown").author("Nobody").duration(100).build()), user);
    workThroughQueue();

    PlaylistImportResponse result = onlyImport(user);
    assertEquals(1, result.getDone());
    assertEquals(List.of(new PlaylistImportResponse.Failure("Unknown", "Nobody", "Not found on YouTube")), result.getFailures());
    Audio audio = audioRepository.findByUser(user).get(0);
    assertEquals("Daylight", audio.getTitle());
    assertEquals("Joji, Diplo", audio.getAuthor());
    assertEquals(SourceUrls.YOUTUBE_WATCH_URL + "ddddddddddd", audio.getSourceUrl());
  }

  @Test
  void spotifySongsWaitWhileSearchesAreRefusedAndOtherImportsGoOn() {
    User other = createUser("other");
    when(ytDlpService.search(any(), anyString(), anyInt())).thenAnswer(call -> {
      youTubePause.beginForSearch(SearchSource.YOUTUBE);
      throw new YouTubeRefusedException();
    });
    importService.start(request(PlaylistSource.SPOTIFY,
      PlaylistSong.builder().title("Daylight").author("Joji").duration(164).build()), user);
    importService.start(youtube(song("aaaaaaaaaaa")), other);

    worker.workOnNext();
    worker.workOnNext();

    PlaylistImportResponse waiting = onlyImport(user);
    assertTrue(waiting.isPaused());
    assertFalse(waiting.isFinished());
    assertTrue(waiting.getFailures().isEmpty(), "nothing is wrong with the song");
    assertEquals(1, onlyImport(other).getDone());

    youTubePause.end();
    reset(ytDlpService);
    when(ytDlpService.search(any(), anyString(), anyInt())).thenReturn(List.of());
    workThroughQueue();
    assertEquals(List.of("Not found on YouTube"), errors(onlyImport(user)));
  }

  @Test
  void recognisesSpotifySongsThatTheUserHasFromYouTube() {
    ownSong(user, "ddddddddddd", "Joji & Diplo - Daylight (Official Audio)", "88rising", 165);
    ownSong(user, "eeeeeeeeeee", "Unknown", "Somebody else", 100);
    ownSong(createUser("other"), "fffffffffff", "Unknown", "Nobody", 100);
    when(spotifyPlaylistReader.read(anyString())).thenReturn(new SpotifyPlaylistReader.SpotifyPlaylist("Mix", List.of(
      PlaylistSong.builder().title("Daylight").author("Joji, Diplo").duration(164).build(),
      PlaylistSong.builder().title("Unknown").author("Nobody").duration(100).build()), false));

    List<PlaylistSong> songs = importService.preview(
      new PlaylistPreviewRequest("https://open.spotify.com/playlist/0123456789abcdefABCDEF"), user).getSongs();
    assertTrue(songs.get(0).getInLibrary());
    assertFalse(songs.get(1).getInLibrary());

    importService.start(request(PlaylistSource.SPOTIFY, songs.get(0)), user);
    workThroughQueue();
    assertEquals(1, onlyImport(user).getDone());
    assertEquals(3, audioRepository.count(), "nothing was downloaded again");
    verify(ytDlpService, never()).search(any(), anyString(), anyInt());
  }

  @Test
  void addsASongOnceWhenThePlaylistHasItTwice() {
    ownSong(user, "ddddddddddd", "Daylight", "Joji", 164);
    PlaylistSong single = PlaylistSong.builder().title("Daylight").author("Joji").duration(164).build();
    PlaylistSong album = PlaylistSong.builder().title("Daylight").author("Joji, Diplo").duration(163).build();
    when(spotifyPlaylistReader.read(anyString())).thenReturn(
      new SpotifyPlaylistReader.SpotifyPlaylist("Mix", List.of(single, album), false));
    assertEquals(1, importService.preview(
      new PlaylistPreviewRequest("https://open.spotify.com/playlist/0123456789abcdefABCDEF"), user).getSongs().size());

    UUID playlistId = importService.start(request(PlaylistSource.SPOTIFY, single, album), user).getPlaylistId();
    workThroughQueue();
    assertTrue(onlyImport(user).getFailures().isEmpty());
    assertEquals(1, playlistAudioRepository.findByPlaylist_Id(playlistId).size());
  }

  @Test
  void limitsNewSongsOnlyWhenThatIsConfigured() {
    assertEquals(200, PlaylistImportService.maxSongs(null));
    assertEquals(200, PlaylistImportService.maxSongs(0));
    assertEquals(80, PlaylistImportService.maxSongs(80));
    assertEquals(200, PlaylistImportService.maxSongs(1000));
  }

  @Test
  void refusesWhatDoesNotFitBeforeAnythingIsCreated() {
    user.setStorageUsed(QUOTA - 1_000_000);
    userRepository.save(user);

    assertStatus(HttpStatus.INSUFFICIENT_STORAGE, () -> importService.start(youtube(song("aaaaaaaaaaa")), user));
    assertStatus(HttpStatus.BAD_REQUEST, () -> importService.start(youtube(songs(51)), user));
    assertEquals(0, playlistRepository.count());
    assertEquals(0, importRepository.count());
  }

  @Test
  void refusesLinksThatAreNotFromYouTube() {
    for (String url : List.of("http://127.0.0.1/secret", "https://example.com/a.mp3")) {
      assertStatus(HttpStatus.BAD_REQUEST, () -> importService.start(
        youtube(PlaylistSong.builder().title("Song").duration(10).url(url).build()), user));
    }
    assertStatus(HttpStatus.BAD_REQUEST, () -> importService.start(
      youtube(PlaylistSong.builder().title("Song").duration(10).build()), user));
  }

  @Test
  void stopsTheWholeImportWhenTheStorageFillsUpMeanwhile() throws Exception {
    importService.start(youtube(song("aaaaaaaaaaa"), song("bbbbbbbbbbb"), song("ccccccccccc")), user);
    worker.workOnNext();
    user = userRepository.findById(user.getId()).orElseThrow();
    user.setStorageUsed(QUOTA);
    userRepository.save(user);

    assertEquals(1, workThroughQueue());

    PlaylistImportResponse result = onlyImport(user);
    assertTrue(result.isFinished());
    assertEquals(1, result.getDone());
    assertEquals(List.of("Storage is full", "Storage is full"), errors(result));
    verify(ytDlpService, times(1)).download(anyString(), any(), anyBoolean());
  }

  @Test
  void retriesOnlyWhatFailed() throws Exception {
    doThrow(new VideoUnavailableException()).when(ytDlpService).download(contains("bbbbbbbbbbb"), any(), anyBoolean());
    UUID id = importService.start(youtube(song("aaaaaaaaaaa"), song("bbbbbbbbbbb")), user).getId();
    assertStatus(HttpStatus.CONFLICT, () -> importService.retry(id, user));
    workThroughQueue();
    assertEquals(List.of("Not available on YouTube"), errors(onlyImport(user)));

    PlaylistImportResponse retried = importService.retry(id, user);
    assertFalse(retried.isFinished());
    assertEquals(1, retried.getDone());
    assertEquals(1, workThroughQueue());
    assertTrue(onlyImport(user).isFinished());
  }

  @Test
  void waitsWhenYouTubeRefusesTheServerInsteadOfFailingEverySong() throws Exception {
    when(ytDlpService.canReachYouTube()).thenReturn(false);
    doThrow(new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Unable to fetch from the provided URL"))
      .when(ytDlpService).download(anyString(), any(), anyBoolean());
    importService.start(youtube(songs(5)), user);

    worker.workOnNext();
    worker.workOnNext();
    assertEquals(2, onlyImport(user).getFailures().size());
    worker.workOnNext();

    PlaylistImportResponse result = onlyImport(user);
    assertTrue(result.isPaused());
    assertFalse(result.isFinished());
    assertTrue(result.getFailures().isEmpty(), "the songs wait for their turn again");
    assertEquals(5, itemRepository.findAll().stream().filter(item -> item.getStatus() == Status.QUEUED).count());
  }

  @Test
  void songsOfTheLibraryDoNotHideThatYouTubeRefuses() throws Exception {
    ownSong(user, "bbbbbbbbbbb");
    when(ytDlpService.canReachYouTube()).thenReturn(false);
    doThrow(new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Unable to fetch from the provided URL"))
      .when(ytDlpService).download(anyString(), any(), anyBoolean());
    importService.start(youtube(song("aaaaaaaaaaa"), song("ccccccccccc"), song("bbbbbbbbbbb"), song("ddddddddddd")), user);

    worker.workOnNext();
    worker.workOnNext();
    assertEquals(PlaylistImportWorker.Turn.FROM_LIBRARY, worker.workOnNext());
    worker.workOnNext();

    PlaylistImportResponse result = onlyImport(user);
    assertTrue(result.isPaused());
    assertEquals(1, result.getDone());
    assertTrue(result.getFailures().isEmpty());
  }

  @Test
  void picksASongUpAgainWhenSomethingBreaksHalfway() throws Exception {
    when(ytDlpService.canReachYouTube()).thenThrow(new IllegalStateException("broken")).thenReturn(true);
    doThrow(new VideoUnavailableException()).when(ytDlpService).download(anyString(), any(), anyBoolean());
    importService.start(youtube(songs(3)), user);

    for (int step = 0; step < 3; step++) {
      worker.step();
    }
    assertEquals(1, itemRepository.findAll().stream().filter(item -> item.getStatus() == Status.RUNNING).count());
    worker.step();

    assertTrue(onlyImport(user).isFinished(), "otherwise the user could never import a playlist again");
    assertEquals(3, onlyImport(user).getFailures().size());
  }

  @Test
  void failsSongsOneByOneWhileYouTubeAnswers() throws Exception {
    doThrow(new VideoUnavailableException()).when(ytDlpService).download(anyString(), any(), anyBoolean());
    importService.start(youtube(songs(4)), user);
    workThroughQueue();

    PlaylistImportResponse result = onlyImport(user);
    assertTrue(result.isFinished());
    assertFalse(result.isPaused());
    assertEquals(4, result.getFailures().size());
  }

  @Test
  void usersTakeTurnsAndHaveOneImportEach() {
    User other = createUser("other");
    importService.start(youtube(songs(3)), user);
    importService.start(youtube(songs(1)), other);
    assertStatus(HttpStatus.CONFLICT, () -> importService.start(youtube(songs(1)), user));

    worker.workOnNext();
    worker.workOnNext();

    assertEquals(1, onlyImport(user).getDone());
    assertTrue(onlyImport(other).isFinished(), "the second user does not wait for all songs of the first");
    assertStatus(HttpStatus.NOT_FOUND, () -> importService.delete(onlyImport(user).getId(), other));
  }

  @Test
  void survivesAPlaylistThatIsDeletedDuringADownload() throws Exception {
    PlaylistImportResponse started = importService.start(youtube(songs(2)), user);
    doAnswer(call -> {
      playlistService.delete(started.getPlaylistId(), user);
      return copyTone(call.getArgument(1));
    }).when(ytDlpService).download(anyString(), any(), anyBoolean());

    assertEquals(1, workThroughQueue(), "the import is gone with its playlist");
    assertEquals(0, importRepository.count());
    assertEquals(1, audioRepository.count());
  }

  @Test
  void cancellingKeepsThePlaylistAndItsSongs() {
    PlaylistImportResponse started = importService.start(youtube(songs(3)), user);
    worker.workOnNext();
    importService.delete(started.getId(), user);

    assertEquals(0, workThroughQueue());
    assertTrue(importService.list(user).isEmpty());
    assertEquals(1, playlistAudioRepository.findByPlaylist_Id(started.getPlaylistId()).size());
  }

  @Test
  void goesOnAfterARestart() {
    importService.start(youtube(songs(1)), user);
    importService.takeNext();
    assertEquals(0, workThroughQueue());

    assertEquals(1, itemRepository.requeueInterrupted());
    assertEquals(1, workThroughQueue());
    assertNull(onlyImport(user).getFailures().stream().findFirst().orElse(null));
  }

  private static Path copyTone(Path directory) throws Exception {
    Path file = directory.resolve("audio.m4a");
    try (InputStream inputStream = new ClassPathResource("audio/tone.m4a").getInputStream()) {
      Files.copy(inputStream, file);
    }
    return file;
  }

  private int workThroughQueue() {
    int worked = 0;
    while (worker.workOnNext() != PlaylistImportWorker.Turn.NOTHING_WAITING) {
      worked++;
    }
    return worked;
  }

  private PlaylistImportResponse onlyImport(User owner) {
    List<PlaylistImportResponse> imports = importService.list(owner);
    assertEquals(1, imports.size());
    return imports.get(0);
  }

  private static List<String> errors(PlaylistImportResponse response) {
    return response.getFailures().stream().map(PlaylistImportResponse.Failure::error).toList();
  }

  private static void assertStatus(HttpStatus status, Runnable action) {
    ResponseStatusException exception = assertThrows(ResponseStatusException.class, action::run);
    assertEquals(status.value(), exception.getStatusCode().value());
  }

  private static StartPlaylistImportRequest youtube(PlaylistSong... songs) {
    return request(PlaylistSource.YOUTUBE, songs);
  }

  private static StartPlaylistImportRequest request(PlaylistSource source, PlaylistSong... songs) {
    return StartPlaylistImportRequest.builder().source(source).title("Mix").songs(new ArrayList<>(List.of(songs))).withThumbnail(false).build();
  }

  private static PlaylistSong song(String videoId) {
    return PlaylistSong.builder().title("Song " + videoId).author("Artist").duration(200)
      .url("https://music.youtube.com/watch?v=" + videoId).build();
  }

  private static PlaylistSong[] songs(int count) {
    return IntStream.range(0, count).mapToObj(index -> song("video%06d".formatted(index))).toArray(PlaylistSong[]::new);
  }

  private static SearchResultResponse listed(String videoId, int duration) {
    return SearchResultResponse.builder().title("Song " + videoId).uploader("Artist").duration(duration)
      .url("https://music.youtube.com/watch?v=" + videoId).build();
  }

  private Audio ownSong(User owner, String videoId) {
    return ownSong(owner, videoId, "Owned", null, null);
  }

  private Audio ownSong(User owner, String videoId, String title, String author, Integer duration) {
    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(owner);
    audio.setTitle(title);
    audio.setAuthor(author);
    audio.setDuration(duration);
    audio.setStorageKey("owned-" + videoId);
    audio.setMimeType("audio/mp4");
    audio.setFileSize(1000L);
    audio.setSourceUrl(SourceUrls.YOUTUBE_WATCH_URL + videoId);
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());
    return audioRepository.save(audio);
  }

  private User createUser(String name) {
    User created = new User();
    created.setUsername(name);
    created.setName(name);
    created.setEmail(name + "@example.com");
    created.setPassword("unused");
    created.setStorageUsed(0L);
    created.setIsAdmin(false);
    created.setEmailVerifiedAt(LocalDateTime.now());
    created.setCreatedAt(LocalDateTime.now());
    created.setUpdatedAt(LocalDateTime.now());
    return userRepository.save(created);
  }
}
