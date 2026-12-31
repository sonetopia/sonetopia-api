package com.sonetopia.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.sonetopia.model.PlaylistSong;
import com.sonetopia.model.PlaylistSource;
import com.sonetopia.model.SearchResultResponse;
import com.sonetopia.service.PlaylistLinks.PlaylistLink;

class PlaylistReadersTest {

  private static final String SPOTIFY_ID = "0123456789abcdefABCDEF";

  @Test
  void recognisesLinksToPlaylistsAndAlbums() {
    Optional<PlaylistLink> spotify = Optional.of(new PlaylistLink(PlaylistSource.SPOTIFY, "playlist/" + SPOTIFY_ID));
    assertEquals(spotify, PlaylistLinks.parse("https://open.spotify.com/playlist/" + SPOTIFY_ID + "?si=abc&utm_source=whatsapp"));
    assertEquals(spotify, PlaylistLinks.parse(" https://open.spotify.com/intl-id/playlist/" + SPOTIFY_ID));
    assertEquals("album/" + SPOTIFY_ID, PlaylistLinks.parse("https://open.spotify.com/album/" + SPOTIFY_ID).orElseThrow().id());

    Optional<PlaylistLink> youtube = Optional.of(new PlaylistLink(PlaylistSource.YOUTUBE, "PLabc_-12345"));
    assertEquals(youtube, PlaylistLinks.parse("https://music.youtube.com/playlist?list=PLabc_-12345&si=x"));
    assertEquals(youtube, PlaylistLinks.parse("https://www.youtube.com/playlist?si=x&list=PLabc_-12345"));
    for (String id : List.of("OLAK5uy_lsoOWwQEuWN_um_Sp1nXBYb0qCNdM8Ns8", "RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs")) {
      assertEquals(id, PlaylistLinks.parse("https://music.youtube.com/playlist?list=" + id).orElseThrow().id());
    }
  }

  @Test
  void leavesSongsAndOtherSitesAlone() {
    for (String url : List.of(
      "https://www.youtube.com/watch?v=jNQXAC9IVRw&list=PLabc",
      "https://youtu.be/jNQXAC9IVRw",
      "https://open.spotify.com/track/" + SPOTIFY_ID,
      "https://open.spotify.com/playlist/../../" + SPOTIFY_ID,
      "https://notyoutube.com/playlist?list=PLabc_-12345",
      // Personal lists: with the server's cookies these would be those of the server's own account.
      "https://www.youtube.com/playlist?list=LL",
      "https://music.youtube.com/playlist?list=LM",
      "https://www.youtube.com/playlist?list=WL",
      "https://www.youtube.com/playlist?list=HL&x=PLabc_-12345",
      "https://www.youtube.com/playlist?list=RDMM",
      "https://open.spotify.com.example.com/playlist/" + SPOTIFY_ID,
      "not a link"
    )) {
      assertTrue(PlaylistLinks.parse(url).isEmpty(), url);
    }
  }

  @Test
  void recognisesLinksToSpotifySongs() {
    Optional<String> song = Optional.of("track/" + SPOTIFY_ID);
    assertEquals(song, PlaylistLinks.parseSpotifySong("https://open.spotify.com/track/" + SPOTIFY_ID + "?si=abc"));
    assertEquals(song, PlaylistLinks.parseSpotifySong(" https://open.spotify.com/intl-id/track/" + SPOTIFY_ID));
    for (String url : List.of(
      "https://open.spotify.com/playlist/" + SPOTIFY_ID,
      "https://open.spotify.com/episode/" + SPOTIFY_ID,
      "https://open.spotify.com/track/../" + SPOTIFY_ID,
      "https://open.spotify.com.example.com/track/" + SPOTIFY_ID,
      "https://www.youtube.com/watch?v=jNQXAC9IVRw",
      "not a link"
    )) {
      assertTrue(PlaylistLinks.parseSpotifySong(url).isEmpty(), url);
    }
  }

  @Test
  void readsASpotifySong() {
    PlaylistSong song = SpotifyReader.parseSong("""
      <html><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{
        "type":"track","name":"Daylight","title":"Daylight","artists":[{"name":"Joji"},{"name":"Diplo"}],"duration":163939
        }}}}}}</script></html>
      """);

    assertEquals("Daylight", song.getTitle());
    assertEquals("Joji, Diplo", song.getAuthor());
    assertEquals(164, song.getDuration());
  }

  @Test
  void saysWhetherASpotifySongIsMissingOrSpotifyChanged() {
    ResponseStatusException missing = assertThrows(ResponseStatusException.class, () -> SpotifyReader.parseSong(
      "<script id=\"__NEXT_DATA__\">{\"props\":{\"pageProps\":{\"status\":404}}}</script>"));
    assertEquals(422, missing.getStatusCode().value());
    assertEquals("This song does not exist on Spotify", missing.getReason());

    ResponseStatusException changed = assertThrows(ResponseStatusException.class, () -> SpotifyReader.parseSong(
      "<script id=\"__NEXT_DATA__\">{\"props\":{\"pageProps\":{\"state\":{\"data\":{\"entity\":{\"name\":\"Daylight\"}}}}}}</script>"));
    assertEquals(502, changed.getStatusCode().value());
  }

  @Test
  void readsTheSongsOfASpotifyPage() {
    SpotifyReader.SpotifyPlaylist playlist = SpotifyReader.parse("""
      <html><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{
        "name":"Road trip","trackList":[
          {"title":"Daylight","subtitle":"Joji,\u00a0Diplo","duration":163939,"entityType":"track"},
          {"title":"An episode","subtitle":"A podcast","duration":1800000,"entityType":"episode"},
          {"title":"No length","subtitle":"Someone","duration":0,"entityType":"track"}
        ]}}}}}}</script></html>
      """);

    assertEquals("Road trip", playlist.title());
    assertFalse(playlist.truncated());
    assertEquals(1, playlist.songs().size());
    assertEquals("Daylight", playlist.songs().get(0).getTitle());
    assertEquals("Joji, Diplo", playlist.songs().get(0).getAuthor());
    assertEquals(164, playlist.songs().get(0).getDuration());
  }

  @Test
  void saysWhetherAPlaylistIsMissingOrSpotifyChanged() {
    ResponseStatusException missing = assertThrows(ResponseStatusException.class, () -> SpotifyReader.parse(
      "<script id=\"__NEXT_DATA__\">{\"props\":{\"pageProps\":{\"status\":404}}}</script>"));
    assertEquals(422, missing.getStatusCode().value());

    for (String page : List.of("<html></html>", "<script id=\"__NEXT_DATA__\">{\"props\":{\"pageProps\":{\"other\":{}}}}</script>")) {
      ResponseStatusException changed = assertThrows(ResponseStatusException.class, () -> SpotifyReader.parse(page));
      assertEquals(502, changed.getStatusCode().value());
    }
  }

  @Test
  void readsAYouTubePlaylistWithoutItsDeletedVideos() {
    YtDlpService.ListedPlaylist playlist = YtDlpService.parsePlaylist(String.join("\n",
      "{\"title\": \"One\", \"channel\": \"A\", \"duration\": 200, \"url\": \"https://www.youtube.com/watch?v=aaaaaaaaaaa\", \"playlist_title\": \"Mix\", \"playlist_count\": 182}",
      "{\"title\": \"[Private video]\", \"duration\": null, \"url\": \"https://www.youtube.com/watch?v=bbbbbbbbbbb\", \"playlist_title\": \"Mix\", \"playlist_count\": 182}"
    ), 200);

    assertEquals("Mix", playlist.title());
    assertEquals(182, playlist.total());
    assertEquals(List.of("One"), playlist.songs().stream().map(SearchResultResponse::getTitle).toList());
  }
}
