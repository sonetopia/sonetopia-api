package com.sonetopia.service;

import com.sonetopia.model.ErrorCode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.model.SearchResultResponse;
import com.sonetopia.model.SearchSource;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class YtDlpService {

  private static final Logger logger = LoggerFactory.getLogger(YtDlpService.class);
  private static final long SEARCH_TIMEOUT_SECONDS = 30;
  // YouTube Music "Songs" filter: drops artist/album/playlist entries that are not fetchable tracks.
  private static final String MUSIC_SONGS_FILTER = "EgWKAQIIAWoKEAkQChAFEAMQBA%3D%3D";
  // Prefer a stream that is AAC already: it is stored as it is, without compressing it a second time.
  private static final String AUDIO_FORMAT = "ba[acodec^=mp4a.40.2]/ba/b";
  // The first video ever uploaded to YouTube, so it is not going away.
  private static final String KNOWN_VIDEO_URL = "https://www.youtube.com/watch?v=jNQXAC9IVRw";
  private static final List<String> UNAVAILABLE_MESSAGES = List.of(
    "Video unavailable", "This video is unavailable", "Private video", "This video has been removed",
    "This video is no longer available"
  );
  private static final List<String> UNSUPPORTED_MESSAGES = List.of("Unsupported URL", "DRM protection");
  private static final List<String> REFUSED_MESSAGES = List.of(
    "HTTP Error 403", "HTTP Error 429", "not a bot", "try again later", "rate-limited"
  );
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final String executable;
  private final long timeoutSeconds;
  private final String cookiesPath;
  private final long maxFilesizeMib;
  private final long maxDurationSeconds;
  private final YouTubePause youTubePause;

  @Autowired
  public YtDlpService(
      @Value("${spring.yt-dlp.path:yt-dlp}") String executable,
      @Value("${spring.yt-dlp.timeout-seconds:180}") long timeoutSeconds,
      @Value("${spring.yt-dlp.cookies-path:}") String cookiesPath,
      @Value("${spring.yt-dlp.max-filesize-mib:100}") long maxFilesizeMib,
      @Value("${spring.yt-dlp.max-duration-seconds:0}") long maxDurationSeconds,
      YouTubePause youTubePause
  ) {
    this.executable = executable;
    this.timeoutSeconds = timeoutSeconds;
    this.cookiesPath = cookiesPath;
    this.maxFilesizeMib = Math.max(1, maxFilesizeMib);
    this.maxDurationSeconds = Math.max(0, maxDurationSeconds);
    this.youTubePause = youTubePause;
  }

  public YtDlpService(String executable, long timeoutSeconds, String cookiesPath) {
    this(executable, timeoutSeconds, cookiesPath, 100, 0, new YouTubePause());
  }

  public YtDlpService(String executable, long timeoutSeconds) {
    this(executable, timeoutSeconds, "");
  }

  public Path download(String url, Path destinationDirectory, boolean withThumbnail) throws IOException {
    validateUrl(url);
    Files.createDirectories(destinationDirectory);

    Path outputTemplate = destinationDirectory.resolve("audio.%(ext)s");
    List<String> command = new ArrayList<>();
    command.add(executable);
    command.add("--no-playlist");
    // A link to a playlist itself is not covered by that: without this, every song in it would be downloaded.
    command.add("--playlist-items");
    command.add("1");
    command.add("--no-progress");
    // Warnings stay on: they explain failures such as expired cookies or a broken JS challenge solver.
    command.add("-f");
    command.add(AUDIO_FORMAT);
    command.add("-x");
    command.add("--audio-format");
    command.add("mp3>mp3/m4a");
    // Only used when the source has neither AAC nor MP3.
    command.add("--audio-quality");
    command.add("192K");
    command.add("--max-filesize");
    command.add(maxFilesizeMib + "M");
    if (maxDurationSeconds > 0) {
      command.add("--match-filter");
      command.add("duration<=" + maxDurationSeconds);
    }
    if (hasCookies() && isYouTubeVideo(url)) {
      command.add("--cookies");
      command.add(cookiesPath);
    }
    command.add("--embed-metadata");
    if (withThumbnail) {
      command.add("--write-thumbnail");
      command.add("--convert-thumbnails");
      command.add("jpg");
    }
    command.add("-o");
    command.add(outputTemplate.toString());
    command.add(url);

    Process process;
    try {
      process = new ProcessBuilder(command).redirectErrorStream(true).start();
    } catch (IOException exception) {
      throw new ApiException(
        ErrorCode.IMPORT_UNAVAILABLE,
        HttpStatus.INTERNAL_SERVER_ERROR,
        "yt-dlp is not installed or not configured",
        exception
      );
    }

    CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> {
      try {
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      } catch (IOException exception) {
        throw new CompletionException(exception);
      }
    });

    boolean finished;
    try {
      finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
    } catch (InterruptedException exception) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new ApiException(ErrorCode.IMPORT_UNAVAILABLE, HttpStatus.INTERNAL_SERVER_ERROR, "Audio import interrupted", exception);
    }

    if (!finished) {
      process.destroyForcibly();
      throw new ApiException(ErrorCode.IMPORT_TIMED_OUT, HttpStatus.GATEWAY_TIMEOUT, "Audio fetch timed out");
    }

    String processOutput = output.join();
    if (process.exitValue() != 0) {
      logger.warn("yt-dlp failed for {}: {}", url, processOutput);
      throw failedDownloadException(processOutput);
    }

    Path audioFile;
    try (Stream<Path> files = Files.list(destinationDirectory)) {
      audioFile = files
        .filter(Files::isRegularFile)
        .filter(AudioFormats::isAudioFile)
        .findFirst()
        .orElse(null);
    }

    // yt-dlp exits 0 without producing a file when it skips a video (size/duration limits, filters).
    if (audioFile == null) {
      logger.warn("yt-dlp produced no audio file for {}: {}", url, processOutput);
      throw missingFileException(processOutput);
    }

    if (Files.size(audioFile) > maxFilesizeMib * 1024 * 1024) {
      Files.deleteIfExists(audioFile);
      throw new ApiException(
        ErrorCode.AUDIO_TOO_LARGE,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Audio file must not exceed " + maxFilesizeMib + " MiB"
      );
    }

    return audioFile;
  }

  static ResponseStatusException failedDownloadException(String processOutput) {
    // First, because YouTube words a rate limit almost like a video that is gone:
    // "Video unavailable. This content isn't available, try again later."
    if (processOutput.contains("[youtube") && isRefused(processOutput)) {
      return new YouTubeRefusedException();
    }
    if (UNAVAILABLE_MESSAGES.stream().anyMatch(processOutput::contains)) {
      return new VideoUnavailableException();
    }
    if (UNSUPPORTED_MESSAGES.stream().anyMatch(processOutput::contains)) {
      return new ApiException(ErrorCode.LINK_NOT_SUPPORTED, HttpStatus.UNPROCESSABLE_CONTENT, "This link is not supported");
    }
    return new ApiException(ErrorCode.IMPORT_FAILED, HttpStatus.UNPROCESSABLE_CONTENT, "Unable to fetch from the provided URL");
  }

  /** Whether YouTube still answers this server, asked without downloading anything. */
  public boolean canReachYouTube() {
    List<String> command = new ArrayList<>(List.of(executable, "--simulate", "--no-playlist", "-f", AUDIO_FORMAT));
    if (hasCookies()) {
      command.add("--cookies");
      command.add(cookiesPath);
    }
    command.add(KNOWN_VIDEO_URL);
    try {
      return runForOutput(command, Math.min(timeoutSeconds, SEARCH_TIMEOUT_SECONDS), "check of YouTube").isSuccess();
    } catch (ResponseStatusException exception) {
      return false;
    }
  }

  ResponseStatusException missingFileException(String processOutput) {
    if (processOutput.contains("larger than max-filesize")) {
      return new ApiException(
        ErrorCode.AUDIO_TOO_LARGE,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Audio file must not exceed " + maxFilesizeMib + " MiB"
      );
    }
    if (maxDurationSeconds > 0 && processOutput.contains("does not pass filter")) {
      return new ApiException(
        ErrorCode.AUDIO_TOO_LONG,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Audio duration must not exceed " + formatDuration(maxDurationSeconds)
      );
    }
    return new ApiException(ErrorCode.IMPORT_FAILED, HttpStatus.UNPROCESSABLE_CONTENT, "Unable to fetch from the provided URL");
  }

  private static String formatDuration(long seconds) {
    return seconds % 60 == 0 ? (seconds / 60) + " minutes" : seconds + " seconds";
  }

  /**
   * Runs one search against a single source and returns up to {@code count} tracks. Throws a 502
   * {@link ResponseStatusException} when the source fails or times out, so callers can fall back to
   * another source; an empty list means the source answered with no tracks. After YouTube refused a search,
   * the next ones fail at once for a while, without asking it (see {@link YouTubePause}).
   */
  public List<SearchResultResponse> search(SearchSource source, String query, int count) {
    if (youTubePause.isActiveForSearch(source)) {
      throw new YouTubeRefusedException();
    }
    long timeout = Math.min(timeoutSeconds, SEARCH_TIMEOUT_SECONDS);
    // Search needs no login, and YouTube answers 403 to search requests carrying some account cookies,
    // so search anonymously first and only retry with cookies (e.g. when the server IP gets a bot check).
    Output output = runForOutput(searchCommand(source, query, count, false), timeout, "search via " + source.label());
    if (!output.isSuccess() && hasCookies()) {
      logger.info("Retrying yt-dlp search via {} with cookies", source.label());
      output = runForOutput(searchCommand(source, query, count, true), timeout, "search via " + source.label());
    }
    if (!output.isSuccess()) {
      throw failedSearchException(source, output.errors());
    }
    return parseSearchResults(output.text(), source.label(), count);
  }

  ResponseStatusException failedSearchException(SearchSource source, String errors) {
    if (source == SearchSource.SOUNDCLOUD || !isRefused(errors)) {
      return new ApiException(ErrorCode.SEARCH_UNAVAILABLE, HttpStatus.BAD_GATEWAY, "Search source is unavailable");
    }
    logger.warn("YouTube refuses searches of this server, {} is skipped for {} minutes",
      source.label(), YouTubePause.SEARCH_LENGTH.toMinutes());
    youTubePause.beginForSearch(source);
    return new YouTubeRefusedException();
  }

  /** Only what made yt-dlp give up counts: a request that failed and was made up for is a warning. */
  private static boolean isRefused(String processOutput) {
    return processOutput.lines()
      .filter(line -> line.startsWith("ERROR:"))
      .anyMatch(line -> REFUSED_MESSAGES.stream().anyMatch(line::contains));
  }

  /** The songs of a public YouTube or YouTube Music playlist, at most {@code limit}, without downloading any. */
  public ListedPlaylist listPlaylist(String playlistId, int limit) {
    long timeout = Math.min(timeoutSeconds, SEARCH_TIMEOUT_SECONDS);
    Output output = runForOutput(playlistCommand(playlistId, limit, false), timeout, "listing of a playlist");
    if (!output.isSuccess() && hasCookies()) {
      output = runForOutput(playlistCommand(playlistId, limit, true), timeout, "listing of a playlist");
    }
    if (!output.isSuccess()) {
      throw isRefused(output.errors()) ? new YouTubeRefusedException()
        : new ApiException(ErrorCode.PLAYLIST_NOT_AVAILABLE, HttpStatus.UNPROCESSABLE_CONTENT, "This playlist is private or does not exist");
    }
    return parsePlaylist(output.text(), limit);
  }

  private List<String> playlistCommand(String playlistId, int limit, boolean withCookies) {
    List<String> command = new ArrayList<>(List.of(
      executable, "--flat-playlist", "--dump-json", "--no-warnings", "--playlist-end", String.valueOf(limit)
    ));
    if (withCookies) {
      command.add("--cookies");
      command.add(cookiesPath);
    }
    command.add("https://www.youtube.com/playlist?list=" + playlistId);
    return command;
  }

  /** @param total how many songs the playlist has, also those that are not listed */
  public record ListedPlaylist(String title, int total, List<SearchResultResponse> songs) {}

  static ListedPlaylist parsePlaylist(String output, int limit) {
    String title = null;
    int total = 0;
    for (String line : output.split("\\R")) {
      if (line.isBlank()) {
        continue;
      }
      try {
        JsonNode node = JSON.readTree(line);
        title = firstText(node, "playlist_title", "playlist");
        total = node.path("playlist_count").asInt(0);
        break;
      } catch (JacksonException exception) {
        // not the line of a song
      }
    }
    // Private and deleted videos are listed too, but without a length.
    List<SearchResultResponse> songs = parseSearchResults(output, SearchSource.YOUTUBE.label(), limit).stream()
      .filter(song -> song.getDuration() != null && song.getDuration() > 0)
      .toList();
    return new ListedPlaylist(title, total, songs);
  }

  private List<String> searchCommand(SearchSource source, String query, int count, boolean withCookies) {
    List<String> command = new ArrayList<>();
    command.add(executable);
    command.add("--flat-playlist");
    command.add("--dump-json");
    command.add("--no-warnings");
    command.add("--playlist-end");
    command.add(String.valueOf(count));
    if (withCookies) {
      command.add("--cookies");
      command.add(cookiesPath);
    }
    command.add(searchTarget(source, query, count));
    return command;
  }

  /**
   * The only links that get the server's cookies. Others may be personal pages, such as the liked videos at
   * {@code /playlist?list=LL}, and would open those of the server's own account.
   */
  static boolean isYouTubeVideo(String url) {
    String canonical = SourceUrls.canonicalize(url);
    return canonical != null && canonical.startsWith(SourceUrls.YOUTUBE_WATCH_URL);
  }

  private boolean hasCookies() {
    return cookiesPath != null && !cookiesPath.isBlank();
  }

  private static String searchTarget(SearchSource source, String query, int count) {
    return switch (source) {
      case YOUTUBE_MUSIC -> "https://music.youtube.com/search?q="
        + URLEncoder.encode(query, StandardCharsets.UTF_8) + "&sp=" + MUSIC_SONGS_FILTER;
      case YOUTUBE -> "ytsearch" + count + ":" + query;
      case SOUNDCLOUD -> "scsearch" + count + ":" + query;
    };
  }

  static List<SearchResultResponse> parseSearchResults(String output, String source, int limit) {
    List<SearchResultResponse> results = new ArrayList<>();
    for (String line : output.split("\\R")) {
      if (line.isBlank()) {
        continue;
      }
      JsonNode node;
      try {
        node = JSON.readTree(line);
      } catch (JacksonException exception) {
        continue;
      }

      String url = firstText(node, "webpage_url", "url");
      String title = firstText(node, "title");
      if (url == null || title == null || !isPlayableUrl(url)) {
        continue;
      }

      results.add(SearchResultResponse.builder()
        .title(title)
        .url(url)
        .uploader(firstText(node, "uploader", "channel", "artist"))
        .duration(node.hasNonNull("duration") ? (int) Math.round(node.get("duration").asDouble()) : null)
        .thumbnail(thumbnail(node, url))
        .source(source)
        .build());
      if (results.size() >= limit) {
        break;
      }
    }
    return results;
  }

  // Music search mixes in artist/album pages (…/browse/…, playlists); only single tracks are fetchable.
  private static boolean isPlayableUrl(String url) {
    URI uri;
    try {
      uri = URI.create(url);
    } catch (IllegalArgumentException exception) {
      return false;
    }
    String scheme = uri.getScheme();
    String host = uri.getHost();
    if (scheme == null || host == null || !(scheme.equals("http") || scheme.equals("https"))) {
      return false;
    }
    if (host.endsWith("youtube.com")) {
      return "/watch".equals(uri.getPath());
    }
    return true;
  }

  private static String firstText(JsonNode node, String... fields) {
    for (String field : fields) {
      JsonNode value = node.get(field);
      if (value != null && value.isString() && !value.asString().isBlank()) {
        return value.asString();
      }
    }
    return null;
  }

  private static String thumbnail(JsonNode node, String url) {
    String direct = firstText(node, "thumbnail");
    if (direct != null) {
      return direct;
    }
    JsonNode thumbnails = node.get("thumbnails");
    if (thumbnails != null && thumbnails.isArray() && !thumbnails.isEmpty()) {
      // yt-dlp lists thumbnails from smallest to largest.
      return firstText(thumbnails.get(thumbnails.size() - 1), "url");
    }
    // YouTube Music flat results carry no thumbnail; derive the standard one from the video id.
    String id = firstText(node, "id");
    if (id != null && id.matches("[\\w-]{11}") && URI.create(url).getHost().endsWith("youtube.com")) {
      return "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
    }
    return null;
  }

  private record Output(boolean isSuccess, String text, String errors) {}

  /** Not a success when yt-dlp exits with an error, which is logged. */
  private Output runForOutput(List<String> command, long timeout, String task) {
    Process process;
    try {
      process = new ProcessBuilder(command).start();
    } catch (IOException exception) {
      throw new ApiException(
        ErrorCode.IMPORT_UNAVAILABLE,
        HttpStatus.INTERNAL_SERVER_ERROR,
        "yt-dlp is not installed or not configured",
        exception
      );
    }

    CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> {
      try {
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      } catch (IOException exception) {
        throw new CompletionException(exception);
      }
    });
    CompletableFuture<String> errors = CompletableFuture.supplyAsync(() -> {
      try {
        return new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
      } catch (IOException exception) {
        return "";
      }
    });

    boolean finished;
    try {
      finished = process.waitFor(timeout, TimeUnit.SECONDS);
    } catch (InterruptedException exception) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new ApiException(ErrorCode.SEARCH_UNAVAILABLE, HttpStatus.INTERNAL_SERVER_ERROR, "Search interrupted", exception);
    }

    if (!finished) {
      process.destroyForcibly();
      logger.warn("yt-dlp {} timed out after {}s", task, timeout);
      throw new ApiException(ErrorCode.SEARCH_UNAVAILABLE, HttpStatus.BAD_GATEWAY, "Search source is unavailable");
    }
    if (process.exitValue() != 0) {
      logger.warn("yt-dlp {} failed with exit code {}: {}",
        task, process.exitValue(), errors.join().strip());
    }
    return new Output(process.exitValue() == 0, output.join(), errors.join());
  }

  private void validateUrl(String url) {
    URI uri;
    try {
      uri = URI.create(url);
    } catch (IllegalArgumentException exception) {
      throw new ApiException(ErrorCode.INVALID_URL, HttpStatus.BAD_REQUEST, "Invalid URL", exception);
    }

    String scheme = uri.getScheme();
    if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
      throw new ApiException(ErrorCode.INVALID_URL, HttpStatus.BAD_REQUEST, "Only HTTP and HTTPS URLs are supported");
    }

    String host = uri.getHost();
    if (host == null || host.isBlank() || uri.getUserInfo() != null || isPrivateHost(host)) {
      throw new ApiException(ErrorCode.URL_HOST_NOT_ALLOWED, HttpStatus.BAD_REQUEST, "URL host is not allowed");
    }
  }

  // ponytail: blocks literal local/private hosts only; add DNS/IP resolution if this is exposed publicly.
  private boolean isPrivateHost(String host) {
    String normalized = host.toLowerCase(Locale.ROOT);
    if (normalized.equals("localhost") || normalized.endsWith(".localhost")) {
      return true;
    }
    if (normalized.equals("::1") || normalized.equals("[::1]")) {
      return true;
    }
    if (normalized.startsWith("127.") || normalized.startsWith("10.")
        || normalized.startsWith("192.168.") || normalized.startsWith("169.254.")) {
      return true;
    }
    if (normalized.startsWith("172.")) {
      String[] parts = normalized.split("\\.");
      if (parts.length > 1) {
        try {
          int secondOctet = Integer.parseInt(parts[1]);
          return secondOctet >= 16 && secondOctet <= 31;
        } catch (NumberFormatException ignored) {
          return false;
        }
      }
    }
    return false;
  }
}
