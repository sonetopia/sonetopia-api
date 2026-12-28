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

import com.sonetopia.model.PlaylistSong;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the names of the songs in a public Spotify playlist or album from the page that Spotify offers for
 * embedding it in other sites. No account and no API key; that page lists the first 100 songs.
 */
@Service
public class SpotifyPlaylistReader {

  static final int MAX_LISTED = 100;

  private static final Duration TIMEOUT = Duration.ofSeconds(15);
  private static final Pattern DATA = Pattern.compile("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", Pattern.DOTALL);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RestClient restClient;

  public SpotifyPlaylistReader(RestClient.Builder restClientBuilder) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(TIMEOUT);
    requestFactory.setReadTimeout(TIMEOUT);
    this.restClient = restClientBuilder.clone().requestFactory(requestFactory).build();
  }

  public record SpotifyPlaylist(String title, List<PlaylistSong> songs, boolean truncated) {}

  /** @param id see {@link PlaylistLinks.PlaylistLink#id()} */
  public SpotifyPlaylist read(String id) {
    String page;
    try {
      page = restClient.get().uri("https://open.spotify.com/embed/" + id).retrieve().body(String.class);
    } catch (RestClientResponseException exception) {
      if (exception.getStatusCode().value() == 404) {
        throw notFound();
      }
      throw unreadable(exception);
    } catch (RestClientException exception) {
      throw unreadable(exception);
    }
    return parse(page == null ? "" : page);
  }

  static SpotifyPlaylist parse(String page) {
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
      throw notFound();
    }
    JsonNode entity = content.at("/state/data/entity");
    JsonNode tracks = entity.path("trackList");
    if (!tracks.isArray()) {
      // Not the fault of the playlist: the page is built differently than it used to be.
      throw unreadable(null);
    }

    List<PlaylistSong> songs = new ArrayList<>();
    for (JsonNode track : tracks) {
      String title = text(track, "title");
      int seconds = Math.round(track.path("duration").asInt(0) / 1000f);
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

  /** Spotify puts non-breaking spaces between the artists. */
  private static String text(JsonNode node, String field) {
    return node.path(field).asString("").replace('\u00a0', ' ').strip();
  }

  private static String limit(String text) {
    return text.length() > 255 ? text.substring(0, 255) : text;
  }

  private static ResponseStatusException notFound() {
    return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "This playlist is private or does not exist");
  }

  private static ResponseStatusException unreadable(Exception cause) {
    return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Spotify could not be read right now", cause);
  }
}
