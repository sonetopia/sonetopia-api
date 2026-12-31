package com.sonetopia.service;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.model.SearchResultResponse;
import com.sonetopia.model.SearchSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YtDlpServiceTest {

  private final YtDlpService ytDlpService = new YtDlpService("yt-dlp", 1);

  @Test
  void rejectsNonHttpUrls() {
    assertThrows(
      ResponseStatusException.class,
      () -> ytDlpService.download("file:///tmp/audio.mp3", Path.of("target/test-storage"), false)
    );
  }

  @Test
  void onlyVideosGetTheCookiesOfTheServer() {
    for (String url : List.of(
      "https://music.youtube.com/watch?v=jNQXAC9IVRw&list=LM",
      "https://youtu.be/jNQXAC9IVRw",
      "https://www.youtube.com/shorts/jNQXAC9IVRw"
    )) {
      assertTrue(YtDlpService.isYouTubeVideo(url), url);
    }
    for (String url : List.of(
      "https://www.youtube.com/playlist?list=LL",
      "https://www.youtube.com/feed/history",
      "https://www.youtube.com/watch?list=WL",
      "https://soundcloud.com/a/b"
    )) {
      assertFalse(YtDlpService.isYouTubeVideo(url), url);
    }
  }

  @Test
  void searchFailsWhenExecutableMissing() {
    YtDlpService missing = new YtDlpService("yt-dlp-does-not-exist", 5);
    ResponseStatusException exception = assertThrows(
      ResponseStatusException.class,
      () -> missing.search(SearchSource.YOUTUBE, "coldplay", 5)
    );
    assertEquals(500, exception.getStatusCode().value());
  }

  @Test
  void leavesASourceAloneForAWhileOnceYouTubeRefusedASearch() {
    YouTubePause pause = new YouTubePause();
    YtDlpService service = new YtDlpService("yt-dlp-does-not-exist", 5, "", 100, 0, pause);

    ResponseStatusException refused = service.failedSearchException(SearchSource.YOUTUBE_MUSIC,
      "ERROR: [youtube:music:search_url] coldplay: Unable to download API page: HTTP Error 403: Forbidden (caused by <HTTPError 403: Forbidden>)");

    assertInstanceOf(YouTubeRefusedException.class, refused);
    assertEquals(502, refused.getStatusCode().value());
    // yt-dlp is missing here, so a 500 says that a search tried to start it
    assertEquals(502, searchStatus(service, SearchSource.YOUTUBE_MUSIC));
    assertEquals(500, searchStatus(service, SearchSource.YOUTUBE));
    assertEquals(500, searchStatus(service, SearchSource.SOUNDCLOUD));

    pause.end();
    assertEquals(500, searchStatus(service, SearchSource.YOUTUBE_MUSIC));
  }

  @Test
  void otherSearchFailuresDoNotStopTheNextSearch() {
    YouTubePause pause = new YouTubePause();
    YtDlpService service = new YtDlpService("yt-dlp", 5, "", 100, 0, pause);

    for (String errors : List.of(
      "",
      "ERROR: [youtube:search] coldplay: Unable to download API page: The read operation timed out",
      "WARNING: [youtube:search] HTTP Error 403: Forbidden. Retrying (1/3)...\nERROR: [youtube:search] coldplay: something else"
    )) {
      assertFalse(service.failedSearchException(SearchSource.YOUTUBE, errors) instanceof YouTubeRefusedException, errors);
    }
    // SoundCloud is the last source there is
    service.failedSearchException(SearchSource.SOUNDCLOUD, "ERROR: [soundcloud:search] HTTP Error 403: Forbidden");

    for (SearchSource source : SearchSource.values()) {
      assertFalse(pause.isActiveForSearch(source));
    }
  }

  private static int searchStatus(YtDlpService service, SearchSource source) {
    return assertThrows(ResponseStatusException.class, () -> service.search(source, "coldplay", 5)).getStatusCode().value();
  }

  @Test
  void parseSearchResultsKeepsOnlyPlayableTracks() {
    String output = String.join("\n",
      "{\"title\": \"Yellow\", \"id\": \"9qnqYL0eNNI\", \"url\": \"https://music.youtube.com/watch?v=9qnqYL0eNNI\", \"webpage_url\": \"https://music.youtube.com/watch?v=9qnqYL0eNNI\"}",
      "{\"title\": \"Coldplay\", \"url\": \"https://music.youtube.com/browse/UCIaFw5VBEK8qaW6nRpx_qnw\"}",
      "not json",
      "{\"title\": \"Coldplay - Yellow (Official Video)\", \"duration\": 273, \"channel\": \"Coldplay\", \"url\": \"https://www.youtube.com/watch?v=yKNxeF4KMsY\", \"thumbnails\": [{\"url\": \"https://i.ytimg.com/small.jpg\"}, {\"url\": \"https://i.ytimg.com/large.jpg\"}]}",
      "{\"title\": \"Yellow\", \"uploader\": \"coldplayofficial\", \"duration\": 30.0, \"webpage_url\": \"https://soundcloud.com/coldplay/yellow\"}"
    );

    List<SearchResultResponse> results = YtDlpService.parseSearchResults(output, "youtube_music", 10);

    assertEquals(3, results.size());
    assertEquals("https://music.youtube.com/watch?v=9qnqYL0eNNI", results.get(0).getUrl());
    assertNull(results.get(0).getDuration());
    assertEquals("https://i.ytimg.com/vi/9qnqYL0eNNI/hqdefault.jpg", results.get(0).getThumbnail());
    assertEquals("youtube_music", results.get(0).getSource());
    assertEquals(273, results.get(1).getDuration());
    assertEquals("Coldplay", results.get(1).getUploader());
    assertEquals("https://i.ytimg.com/large.jpg", results.get(1).getThumbnail());
    assertEquals("https://soundcloud.com/coldplay/yellow", results.get(2).getUrl());
    assertEquals(30, results.get(2).getDuration());
  }

  @Test
  void parseSearchResultsRespectsLimit() {
    String line = "{\"title\": \"T\", \"url\": \"https://www.youtube.com/watch?v=%s\"}";
    String output = String.join("\n", line.formatted("a"), line.formatted("b"), line.formatted("c"));

    assertEquals(2, YtDlpService.parseSearchResults(output, "youtube", 2).size());
  }

  @Test
  void tellsAVideoThatIsGoneFromAServerThatIsRefused() {
    for (String message : List.of(
      "Video unavailable. This video is not available",
      "This video is unavailable",
      "Private video. Sign in if you've been granted access to this video",
      "Video unavailable. This video has been removed by the uploader"
    )) {
      ResponseStatusException gone = YtDlpService.failedDownloadException("ERROR: [youtube] Os4HO32m4iM: " + message);
      assertInstanceOf(VideoUnavailableException.class, gone);
      assertEquals(422, gone.getStatusCode().value());
      assertEquals("This video is not available", gone.getReason());
    }
    for (String message : List.of(
      "Video unavailable. This content isn't available, try again later. The current session has been rate-limited by YouTube",
      "Sign in to confirm you're not a bot",
      "Unable to download API page: HTTP Error 429: Too Many Requests"
    )) {
      ResponseStatusException refused = YtDlpService.failedDownloadException("ERROR: [youtube] Os4HO32m4iM: " + message);
      assertInstanceOf(YouTubeRefusedException.class, refused);
      assertEquals(502, refused.getStatusCode().value());
    }
  }

  @Test
  void recognisesARefusalAfterTheVideoWasFound() {
    assertInstanceOf(YouTubeRefusedException.class, YtDlpService.failedDownloadException(String.join("\n",
      "[youtube] Extracting URL: https://www.youtube.com/watch?v=Qlsu7RhOnsQ",
      "[info] Qlsu7RhOnsQ: Downloading 1 format(s): 140",
      "ERROR: unable to download video data: HTTP Error 403: Forbidden")));
  }

  @Test
  void onlyBlamesTheLinkWhenItIsToBlame() {
    assertEquals("This link is not supported", YtDlpService.failedDownloadException(
      "ERROR: Unsupported URL: https://example.com/").getReason());
    assertEquals("This link is not supported", YtDlpService.failedDownloadException(
      "ERROR: [DRM] The requested site is known to use DRM protection. It will NOT be supported.").getReason());
    // Another site that refuses says nothing about YouTube, and a warning is not what it failed for.
    assertEquals("Unable to fetch from the provided URL", YtDlpService.failedDownloadException(
      "ERROR: [soundcloud] a/b: HTTP Error 403: Forbidden").getReason());
    assertEquals("Unable to fetch from the provided URL", YtDlpService.failedDownloadException(
      "WARNING: [youtube] HTTP Error 403: Forbidden. Retrying (1/3)...\nERROR: Requested format is not available").getReason());
  }

  @Test
  void cannotReachYouTubeWithoutYtDlp() {
    assertFalse(new YtDlpService("yt-dlp-does-not-exist", 5).canReachYouTube());
  }

  @Test
  void missingFileExplainsFilesizeLimit() {
    YtDlpService service = new YtDlpService("yt-dlp", 1, "", 250, 0, new YouTubePause());

    ResponseStatusException exception = service.missingFileException(
      "[download] File is larger than max-filesize (300000000 bytes > 262144000 bytes). Aborting."
    );

    assertEquals(422, exception.getStatusCode().value());
    assertEquals("Audio file must not exceed 250 MiB", exception.getReason());
  }

  @Test
  void missingFileExplainsDurationLimit() {
    YtDlpService service = new YtDlpService("yt-dlp", 1, "", 100, 3600, new YouTubePause());

    ResponseStatusException exception = service.missingFileException(
      "[download] Coldplay - Yellow (Official Video) does not pass filter (duration<=3600), skipping .."
    );

    assertEquals(422, exception.getStatusCode().value());
    assertEquals("Audio duration must not exceed 60 minutes", exception.getReason());
  }

  @Test
  void missingFileIgnoresFilterMessageWhenNoDurationLimit() {
    ResponseStatusException exception = ytDlpService.missingFileException("x does not pass filter (y), skipping ..");

    assertEquals("Unable to fetch from the provided URL", exception.getReason());
  }

  @Test
  void missingFileFallsBackToGenericMessage() {
    ResponseStatusException exception = ytDlpService.missingFileException("something else happened");

    assertEquals("Unable to fetch from the provided URL", exception.getReason());
  }

  @Test
  void rejectsPrivateHosts() {
    assertThrows(
      ResponseStatusException.class,
      () -> ytDlpService.download("http://127.0.0.1/audio.mp3", Path.of("target/test-storage"), false)
    );
  }
}
