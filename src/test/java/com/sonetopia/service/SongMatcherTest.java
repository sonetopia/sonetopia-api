package com.sonetopia.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.sonetopia.model.LibrarySong;
import com.sonetopia.model.SearchResultResponse;

class SongMatcherTest {

  @Test
  void prefersTheUploadOfTheLabelOverVideosAndLyrics() {
    assertBest("own", "COME THRU", "Joji", 153,
      video("official", "Joji - COME THRU (Official Audio)", "88rising", 154),
      video("lyrics", "Joji - COME THRU (LYRICS)", "Time Lyrics", 153),
      video("own", "COME THRU", "Joji", 154));
  }

  @Test
  void leavesOutOtherRecordingsAndOtherLengths() {
    assertNone("Glimpse of Us", "Joji", 233,
      video("live", "Joji - Glimpse of us [Live]", "Joji", 233),
      video("cover", "Joji - Glimpse of Us (cover)", "Someone", 233),
      video("slowed", "joji - glimpse of us (slowed + reverb)", "slowave", 235),
      video("long", "Joji - Glimpse of Us (Official Video)", "Joji", 240),
      video("unknown length", "Joji - Glimpse of Us", "Joji", null));
  }

  @Test
  void findsALiveVersionOnlyWhenThatIsWhatWasAskedFor() {
    SearchResultResponse studio = video("studio", "Eagles - Hotel California (Official Audio)", "Eagles", 432);
    SearchResultResponse live = video("live", "Hotel California (Live On MTV, 1994)", "Eagles", 433);

    assertBest("live", "Hotel California - Live On MTV, 1994", "Eagles", 432, studio, live);
    assertBest("studio", "Hotel California - 2013 Remaster", "Eagles", 432, studio, live);
  }

  @Test
  void doesNotMistakeAWordOfTheTitleForAnotherRecording() {
    assertBest("own", "Live Forever", "Oasis", 276, video("own", "Oasis - Live Forever (Official Audio)", "Oasis", 276));
  }

  @Test
  void ignoresGuestsAccentsAndPunctuation() {
    assertBest("own", "WHY AM I STILL IN LA (feat. Shlohmo & D33J)", "Joji, D33J, Shlohmo", 200,
      video("own", "WHY AM I STILL IN LA", "Joji", 200));
    assertBest("own", "Déjà Vu", "Beyoncé, JAY-Z", 240, video("own", "Beyonce - Deja Vu ft. Jay-Z", "beyonceVEVO", 241));
  }

  @Test
  void readsOtherScripts() {
    assertBest("own", "夜に駆ける", "YOASOBI", 261, video("own", "YOASOBI「夜に駆ける」 Official Music Video", "Ayase / YOASOBI", 262));
    // The artist is written differently there: only believed for a top result of the very same length.
    assertBest("own", "First Love", "Hikaru Utada", 258, video("own", "宇多田ヒカル - First Love", "宇多田ヒカル", 258));
    assertNone("First Love", "Hikaru Utada", 258, video("other", "Some Band - First Love", "Some Band", 261));
  }

  @Test
  void recognisesTheSameRecordingInTheLibraryWhateverItWasImportedFrom() {
    for (LibrarySong own : List.of(
      own("ATTENTION", "Joji", 129),
      own("Joji - ATTENTION (Official Audio)", "88rising", 131),
      own("Attention [Official Music Video] HD", "JojiVEVO, Joji", 127),
      own("joji - attention (lyrics)", null, 129)
    )) {
      assertTrue(SongMatcher.identical("ATTENTION", "Joji", 129, List.of(own)).isPresent(), own.toString());
    }
    assertTrue(SongMatcher.identical("Hotel California - 2013 Remaster", "Eagles", 391,
      List.of(own("Eagles - Hotel California", "Eagles", 391))).isPresent());
    assertTrue(SongMatcher.identical("WHY AM I STILL IN LA (feat. Shlohmo & D33J)", "Joji, D33J, Shlohmo", 200,
      List.of(own("WHY AM I STILL IN LA", "Joji", 200))).isPresent());
    assertTrue(SongMatcher.identical("夜に駆ける", "YOASOBI", 261,
      List.of(own("YOASOBI「夜に駆ける」 Official Music Video", "Ayase / YOASOBI", 262))).isPresent());
  }

  @Test
  void doesNotTakeASimilarSongOfTheLibraryForTheSameOne() {
    for (LibrarySong own : List.of(
      own("Going Home", "Joji", 200),
      own("Home (Live)", "Joji", 200),
      own("Home (Slowed)", "Joji", 200),
      own("Home - Acoustic", "Joji", 200),
      own("Joji - Home (cover)", "Someone", 200),
      own("Home", "Another Band", 200),
      own("Home", null, 200),
      own("Home", "Joji", 204),
      own("Home", "Joji", null)
    )) {
      assertTrue(SongMatcher.identical("Home", "Joji", 200, List.of(own)).isEmpty(), own.toString());
    }
    assertTrue(SongMatcher.identical("Home", null, 200, List.of(own("Home", "Joji", 200))).isEmpty());
  }

  @Test
  void takesTheClosestLengthOfTwoIdenticalSongs() {
    LibrarySong closest = own("Home", "Joji", 201);
    assertEquals(closest, SongMatcher.identical("Home", "Joji", 200, List.of(own("Home", "Joji", 203), closest)).orElseThrow());
  }

  private static LibrarySong own(String title, String author, Integer duration) {
    return new LibrarySong(UUID.randomUUID(), title, author, duration, null);
  }

  private static void assertBest(String id, String title, String author, int duration, SearchResultResponse... candidates) {
    assertEquals(id, SongMatcher.best(title, author, duration, List.of(candidates)).orElseThrow().getUrl());
  }

  private static void assertNone(String title, String author, int duration, SearchResultResponse... candidates) {
    assertTrue(SongMatcher.best(title, author, duration, List.of(candidates)).isEmpty());
  }

  private static SearchResultResponse video(String id, String title, String channel, Integer duration) {
    return SearchResultResponse.builder().url(id).title(title).uploader(channel).duration(duration).build();
  }
}
