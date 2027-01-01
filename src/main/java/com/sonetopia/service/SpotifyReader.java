package com.sonetopia.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.model.ErrorCode;
import com.sonetopia.model.PlaylistSong;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the name of a Spotify song, or those of the songs in a public playlist or album, from the page that
 * Spotify offers for embedding it in other sites. No account and no API key; that page lists the first 100 songs.
 */
@Service
public class SpotifyReader {

  static final int MAX_LISTED = 100;

  private static final String NO_PLAYLIST = "This playlist is private or does not exist";
  private static final String NO_SONG = "This song does not exist on Spotify";
  private static final Duration TIMEOUT = Duration.ofSeconds(15);
  private static final Pattern DATA = Pattern.compile("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", Pattern.DOTALL);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RestClient restClient;

  public SpotifyReader(RestClient.Builder restClientBuilder) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(TIMEOUT);
    requestFactory.setReadTimeout(TIMEOUT);
    this.restClient = restClientBuilder.clone().requestFactory(requestFactory).build();
  }

  public record SpotifyPlaylist(String title, List<PlaylistSong> songs, boolean truncated) {}

  /** @param id see {@link PlaylistLinks.PlaylistLink#id()} */
  public SpotifyPlaylist read(String id) {
    return parse(load(id, NO_PLAYLIST));
  }

  /** @param id see {@link PlaylistLinks#parseSpotifySong} */
  public PlaylistSong readSong(String id) {
    return parseSong(load(id, NO_SONG));
  }

  private String load(String id, String notFound) {
    try {
      String page = restClient.get().uri("https://open.spotify.com/embed/" + id).retrieve().body(String.class);
      return page == null ? "" : page;
    } catch (RestClientResponseException exception) {
      if (exception.getStatusCode().value() == 404) {
        throw notFound(notFound);
      }
      throw unreadable(exception);
    } catch (RestClientException exception) {
      throw unreadable(exception);
    }
  }

  private static JsonNode entity(String page, String notFound) {
    Matcher data = DATA.matcher(page);
    if (!data.find()) {
      throw unreadable(null);
    }

    JsonNode content;
    try {
      content = JSON.readTree(data.group(1)).at("/props/pageProps");
    } catch (JacksonException exception) {
      throw unreadable(exception);
    }
    if (content.path("status").asInt(200) == 404) {
      throw notFound(notFound);
    }
    return content.at("/state/data/entity");
  }

  static PlaylistSong parseSong(String page) {
    JsonNode entity = entity(page, NO_SONG);
    List<String> artists = new ArrayList<>();
    for (JsonNode artist : entity.path("artists")) {
      artists.add(text(artist, "name"));
    }
    String title = text(entity, "name");
    int seconds = seconds(entity);
    if (title.isEmpty() || artists.isEmpty() || seconds <= 0) {
      throw unreadable(null);
    }
    return PlaylistSong.builder()
      .title(limit(title))
      .author(limit(String.join(", ", artists)))
      .duration(seconds)
      .build();
  }

  static SpotifyPlaylist parse(String page) {
    JsonNode entity = entity(page, NO_PLAYLIST);
    JsonNode tracks = entity.path("trackList");
    if (!tracks.isArray()) {
      // Not the fault of the playlist: the page is built differently than it used to be.
      throw unreadable(null);
    }

    List<PlaylistSong> songs = new ArrayList<>();
    for (JsonNode track : tracks) {
      String title = text(track, "title");
      int seconds = seconds(track);
      // Playlists may hold podcast episodes as well.
      if (title.isEmpty() || seconds <= 0 || !"track".equals(track.path("entityType").asString("track"))) {
        continue;
      }
      songs.add(PlaylistSong.builder()
        .title(limit(title))
        .author(limit(text(track, "subtitle")))
        .duration(seconds)
        .build());
    }
    String title = text(entity, "name");
    return new SpotifyPlaylist(title.isEmpty() ? text(entity, "title") : title, songs, tracks.size() >= MAX_LISTED);
  }

  private static int seconds(JsonNode node) {
    return Math.round(node.path("duration").asInt(0) / 1000f);
  }

  /** Spotify puts non-breaking spaces between the artists. */
  private static String text(JsonNode node, String field) {
    return node.path(field).asString("").replace('\u00a0', ' ').strip();
  }

  private static String limit(String text) {
    return text.length() > 255 ? text.substring(0, 255) : text;
  }

  private static ResponseStatusException notFound(String message) {
    return new ApiException(NO_SONG.equals(message) ? ErrorCode.SONG_NOT_FOUND : ErrorCode.PLAYLIST_NOT_AVAILABLE,
      HttpStatus.UNPROCESSABLE_CONTENT, message);
  }

  private static ResponseStatusException unreadable(Exception cause) {
    return new ApiException(ErrorCode.SPOTIFY_UNAVAILABLE, HttpStatus.BAD_GATEWAY, "Spotify could not be read right now", cause);
  }
}
