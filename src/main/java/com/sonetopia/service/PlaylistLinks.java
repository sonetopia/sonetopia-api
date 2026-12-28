package com.sonetopia.service;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sonetopia.model.PlaylistSource;

/** Tells a link to a playlist (or album) from a link to a song. */
public final class PlaylistLinks {

  private static final Pattern YOUTUBE_LIST = Pattern.compile("(?:^|&)list=([\\w-]{2,64})(?:&|$)");
  // Shared links may name a language first: /intl-id/album/...
  private static final Pattern SPOTIFY_PATH = Pattern.compile("^(?:/intl-[a-z-]+)?/(playlist|album)/([A-Za-z0-9]{22})/?$");

  private PlaylistLinks() {}

  /** @param id for Spotify with its kind in front, e.g. {@code playlist/1hKU7WzCZVPQ5EBfpatPDP} */
  public record PlaylistLink(PlaylistSource source, String id) {}

  /**
   * Empty for anything that is not a playlist. A song that was opened from a playlist
   * ({@code watch?v=...&list=...}) is a song.
   */
  public static Optional<PlaylistLink> parse(String url) {
    URI uri;
    try {
      uri = URI.create(url.trim());
    } catch (IllegalArgumentException exception) {
      return Optional.empty();
    }
    if (uri.getHost() == null || uri.getRawPath() == null) {
      return Optional.empty();
    }

    String host = uri.getHost().toLowerCase(Locale.ROOT);
    if (host.equals("open.spotify.com")) {
      Matcher path = SPOTIFY_PATH.matcher(uri.getRawPath());
      return path.matches()
        ? Optional.of(new PlaylistLink(PlaylistSource.SPOTIFY, path.group(1) + "/" + path.group(2)))
        : Optional.empty();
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
}
