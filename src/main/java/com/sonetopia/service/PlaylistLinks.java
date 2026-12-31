package com.sonetopia.service;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sonetopia.model.PlaylistSource;

/** Tells a link to a playlist (or album) from a link to a song. */
public final class PlaylistLinks {

  /**
   * Only lists that people make or that YouTube Music publishes. Never the personal ones (LL and LM are what someone
   * liked, WL what they saved for later): read with the server's cookies, those are the ones of the server's own account.
   */
  private static final Pattern YOUTUBE_LIST = Pattern.compile(
    "(?:^|&)list=((?:PL|UU|OLAK5uy_|RDCLAK5uy_)[\\w-]{8,64})(?:&|$)");
  private static final String SPOTIFY_HOST = "open.spotify.com";
  private static final String SPOTIFY_SONG = "track/";
  // Shared links may name a language first: /intl-id/album/...
  private static final Pattern SPOTIFY_PATH = Pattern.compile("^(?:/intl-[a-z-]+)?/(playlist|album|track)/([A-Za-z0-9]{22})/?$");

  private PlaylistLinks() {}

  /** @param id for Spotify with its kind in front, e.g. {@code playlist/1hKU7WzCZVPQ5EBfpatPDP} */
  public record PlaylistLink(PlaylistSource source, String id) {}

  /**
   * Empty for anything that is not a playlist. A song that was opened from a playlist
   * ({@code watch?v=...&list=...}) is a song.
   */
  public static Optional<PlaylistLink> parse(String url) {
    URI uri = uri(url);
    if (uri == null) {
      return Optional.empty();
    }

    String host = uri.getHost().toLowerCase(Locale.ROOT);
    if (host.equals(SPOTIFY_HOST)) {
      return spotifyId(uri).filter(id -> !id.startsWith(SPOTIFY_SONG))
        .map(id -> new PlaylistLink(PlaylistSource.SPOTIFY, id));
    }
    if ((host.equals("youtube.com") || host.endsWith(".youtube.com"))
        && uri.getRawPath().equals("/playlist") && uri.getRawQuery() != null) {
      Matcher list = YOUTUBE_LIST.matcher(uri.getRawQuery());
      return list.find()
        ? Optional.of(new PlaylistLink(PlaylistSource.YOUTUBE, list.group(1)))
        : Optional.empty();
    }
    return Optional.empty();
  }

  /** The id of a single song on Spotify with its kind in front, e.g. {@code track/11dFghVXANMlKmJXsNCbNl}. */
  public static Optional<String> parseSpotifySong(String url) {
    URI uri = uri(url);
    return uri == null || !uri.getHost().equalsIgnoreCase(SPOTIFY_HOST)
      ? Optional.empty()
      : spotifyId(uri).filter(id -> id.startsWith(SPOTIFY_SONG));
  }

  private static Optional<String> spotifyId(URI uri) {
    Matcher path = SPOTIFY_PATH.matcher(uri.getRawPath());
    return path.matches() ? Optional.of(path.group(1) + "/" + path.group(2)) : Optional.empty();
  }

  /** Null when it has no host and path. */
  private static URI uri(String url) {
    try {
      URI uri = URI.create(url.trim());
      return uri.getHost() == null || uri.getRawPath() == null ? null : uri;
    } catch (IllegalArgumentException exception) {
      return null;
    }
  }
}
