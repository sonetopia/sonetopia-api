package com.sonetopia.service;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.sonetopia.model.LibrarySong;
import com.sonetopia.model.SearchResultResponse;
import com.sonetopia.model.SearchSource;

import lombok.RequiredArgsConstructor;

/** Finds the YouTube video of a song of which only the name, the artist and the length are known. */
@Service
@RequiredArgsConstructor
public class SongMatcher {

  private static final int CANDIDATES = 10;
  /** Another cut of a song is rarely this close in length, while uploads of the same one differ by a second or two. */
  private static final int MAX_DIFFERENCE_SECONDS = 5;

  private static final Pattern FEATURING = Pattern.compile("(?i)[(\\[]\\s*(?:feat|ft|with)\\b[^)\\]]*[)\\]]|\\b(?:feat|ft)\\.? .*$");
  /** "Song - Remastered 2011", "Song - Radio Edit": what follows says which version it is. */
  private static final Pattern VERSION = Pattern.compile("\\s[-–]\\s.*$");
  private static final Pattern NO_LETTER_OR_DIGIT = Pattern.compile("[^\\p{L}\\p{N}]+");

  /** A different recording when only one of the two says so. */
  private static final List<String> OTHER_RECORDINGS = List.of(
    "live", "cover", "karaoke", "instrumental", "remix", "slowed", "reverb", "sped up", "speed up", "nightcore", "8d",
    "acoustic", "demo", "mashup", "loop", "1 hour", "reaction", "tutorial", "parody", "bass boosted", "colors show"
  );

  /** For the library: nobody hears back what was taken for the same song, so it has to be closer than a search result. */
  private static final int MAX_IDENTICAL_DIFFERENCE_SECONDS = 3;
  /** What uploads add to the name of a song without it being another recording. */
  private static final Pattern DECORATION = Pattern.compile(
    "\\b(?:official|audio|music|video|mv|m v|visuali[sz]er|lyrics?|lirik|hd|hq|4k|explicit|(?:\\d{4} )?remaster(?:ed)?(?: \\d{4})?(?: version)?)\\b");

  private final YtDlpService ytDlpService;

  /** The canonical link of the best match, or empty when nothing is surely this song. */
  public Optional<String> find(String title, String author, Integer duration) {
    String query = author == null || author.isBlank() ? title : title + " " + firstArtist(author);
    List<SearchResultResponse> candidates = ytDlpService.search(SearchSource.YOUTUBE, query, CANDIDATES);
    return best(title, author, duration, candidates).map(match -> SourceUrls.canonicalize(match.getUrl()));
  }

  /**
   * The very same recording in the library, whichever upload it came from: "Joji - ATTENTION (Official Audio)" is
   * "ATTENTION" by Joji when it is as long. A live version, a remix or a song whose name only sounds alike is not.
   */
  static Optional<LibrarySong> identical(String title, String author, Integer duration, List<LibrarySong> library) {
    if (author == null || duration == null) {
      return Optional.empty();
    }
    List<String> artists = artists(author);
    String name = bareName(title, artists);
    return library.stream()
      .filter(song -> song.duration() != null && Math.abs(song.duration() - duration) <= MAX_IDENTICAL_DIFFERENCE_SECONDS)
      .filter(song -> bareName(song.title(), artists).equals(name))
      .filter(song -> artists.stream().anyMatch(artist ->
        contains(words(song.author()), artist) || contains(words(song.title()), artist)))
      .min(Comparator.comparingInt(song -> Math.abs(song.duration() - duration)));
  }

  /** The words of a title without its artists, guests and decoration, or all of them when nothing else is left. */
  private static String bareName(String title, List<String> artists) {
    if (title == null) {
      return "";
    }
    String all = words(title);
    String name = " " + words(FEATURING.matcher(title).replaceAll("")) + " ";
    for (String artist : artists) {
      name = name.replace(" " + artist + " ", " ");
    }
    name = DECORATION.matcher(name).replaceAll(" ").replaceAll(" +", " ").strip();
    return name.isEmpty() ? all : name;
  }

  private static List<String> artists(String author) {
    return author == null ? List.of() : Arrays.stream(author.split(",")).map(SongMatcher::words)
      .map(artist -> artist.replaceAll(" topic$", ""))
      .filter(artist -> !artist.isEmpty()).toList();
  }

  static Optional<SearchResultResponse> best(
      String title, String author, Integer duration, List<SearchResultResponse> candidates) {
    SearchResultResponse best = null;
    double bestScore = Double.NEGATIVE_INFINITY;
    for (int rank = 0; rank < candidates.size(); rank++) {
      double score = score(title, author, duration, candidates.get(rank), rank);
      if (score > bestScore) {
        best = candidates.get(rank);
        bestScore = score;
      }
    }
    return Optional.ofNullable(best);
  }

  /** Negative infinity for a video that is not this song. */
  private static double score(String title, String author, Integer duration, SearchResultResponse candidate, int rank) {
    final double no = Double.NEGATIVE_INFINITY;
    if (candidate.getDuration() == null || candidate.getTitle() == null) {
      return no;
    }
    int difference = duration == null ? 0 : Math.abs(candidate.getDuration() - duration);
    if (difference > MAX_DIFFERENCE_SECONDS) {
      return no;
    }

    String song = words(title);
    String name = words(VERSION.matcher(FEATURING.matcher(title).replaceAll("")).replaceAll(""));
    String video = words(candidate.getTitle());
    String channel = words(candidate.getUploader());
    if (name.isEmpty()) {
      name = song;
    }
    if (!contains(video, name)) {
      return no;
    }
    for (String word : OTHER_RECORDINGS) {
      if (contains(video, word) != contains(song, word)) {
        return no;
      }
    }

    List<String> artists = artists(author);
    boolean isOwnChannel = artists.stream().anyMatch(artist -> isChannelOf(channel, artist));
    boolean isNamed = isOwnChannel || artists.stream().anyMatch(artist -> contains(video, artist));
    // Artists may be written in another script there, so the first results get the benefit of an exact length.
    if (!artists.isEmpty() && !isNamed && (rank > 1 || difference > 1)) {
      return no;
    }

    double score = -1.5 * difference - 0.1 * rank;
    score += isOwnChannel ? 4 : 0;
    score += isNamed ? 2 : 0;
    // The upload of the record label: nothing but the song itself.
    score += isOwnChannel && (video.equals(song) || video.equals(name)) ? 4 : 0;
    score += contains(video, "official audio") ? 2 : 0;
    score -= contains(video, "lyrics") || contains(video, "lyric") || contains(video, "lirik") ? 2 : 0;
    score -= contains(video, "video") ? 1 : 0;
    return score;
  }

  /** "Adele", "AdeleVEVO", "Adele - Topic", "Adele Official", but not "Adele Fans". */
  private static boolean isChannelOf(String channel, String artist) {
    return compact(channel).replaceAll("(?:topic|vevo|official|music|channel|tv)+$", "").equals(compact(artist));
  }

  private static String firstArtist(String author) {
    return author.split(",")[0].strip();
  }

  /** Lower case words without accents and punctuation, with one space in between. */
  private static String words(String text) {
    if (text == null) {
      return "";
    }
    String plain = Normalizer.normalize(text, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
      // "Don't" and "Dont" are the same word
      .replaceAll("['’`]", "");
    return NO_LETTER_OR_DIGIT.matcher(plain).replaceAll(" ").strip();
  }

  private static String compact(String words) {
    return words.replace(" ", "");
  }

  /** Whole words only, except in scripts that write without spaces. */
  private static boolean contains(String text, String words) {
    if ((" " + text + " ").contains(" " + words + " ")) {
      return true;
    }
    boolean hasNoSpaces = words.codePoints().anyMatch(letter -> letter >= 0x2E80);
    return hasNoSpaces && compact(text).contains(compact(words));
  }
}
