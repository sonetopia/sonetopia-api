package com.sonetopia.service;

import com.sonetopia.model.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;

import com.sonetopia.entity.Audio;
import com.sonetopia.entity.User;
import com.sonetopia.model.AudioMetadata;
import com.sonetopia.model.AudioResponse;
import com.sonetopia.model.AudioCoverResponse;
import com.sonetopia.model.CreateAudioRequest;
import com.sonetopia.model.CreateAudioFromTempRequest;
import com.sonetopia.model.FetchAudioRequest;
import com.sonetopia.model.FetchedAudioResponse;
import com.sonetopia.model.LyricsFileResponse;
import com.sonetopia.model.PlaylistSong;
import com.sonetopia.model.UpdateAudioRequest;
import com.sonetopia.model.UpdateLyricsRequest;
import com.sonetopia.repository.AudioRepository;

@Service 
public class AudioService {

  private static final Logger logger = LoggerFactory.getLogger(AudioService.class);

  @Autowired 
  private AudioRepository audioRepository;
  
  @Autowired 
  private ValidationService validationService;

  @Autowired
  private LocalAudioStorageService localAudioStorageService;

  @Autowired
  private StorageQuotaService storageQuotaService;

  @Autowired
  private AudioMetadataService audioMetadataService;

  @Autowired
  private YtDlpService ytDlpService;

  @Autowired
  private SpotifyReader spotifyReader;

  @Autowired
  private SongMatcher songMatcher;

  @Value("${spring.storage.temp-audio-ttl-minutes:60}")
  private long tempAudioTtlMinutes;

  private AudioResponse toAudioResponse(Audio audio) {
    return AudioResponse.builder()
        .id(audio.getId())
        .title(audio.getTitle())
        .type(audio.getType())
        .author(audio.getAuthor())
        .album(audio.getAlbum())
        .year(audio.getYear())
        .coverVersion(audio.getCoverVersion())
        .mimeType(audio.getMimeType())
        .fileSize(audio.getFileSize())
        .duration(audio.getDuration())
        .createdAt(audio.getCreatedAt())
        .updatedAt(audio.getUpdatedAt())
        .lrclibId(audio.getLrclibId())
        .lyricsPinned(audio.isLyricsPinned())
        .hasLyricsFile(audio.getLyricStorageKey() != null)
        .lyricsFileVersion(audio.getLyricVersion())
        .build();
  }

  @Transactional(rollbackFor = {IOException.class, RuntimeException.class})
  public AudioResponse create(CreateAudioRequest request, User user) throws IOException {
    validationService.validate(request);

    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(user);

    MultipartFile audioFile = request.getAudioFile();
    MultipartFile imageCover = request.getImageCover();
    MultipartFile lyricsFile = request.getLyricsFile();
    boolean hasLyricsFile = lyricsFile != null && !lyricsFile.isEmpty();
    if (hasLyricsFile) {
      // Reject a bad file before anything is charged or written.
      localAudioStorageService.validateLyricsFile(lyricsFile);
    }
    long uploadSize = audioFile.getSize()
      + (imageCover == null ? 0L : imageCover.getSize())
      + (hasLyricsFile ? lyricsFile.getSize() : 0L);
    storageQuotaService.addUsage(user, uploadSize);
    
    audio.setTitle(request.getTitle());
    audio.setType(request.getType());
    audio.setAuthor(request.getAuthor());
    audio.setAlbum(request.getAlbum());
    audio.setYear(request.getYear());
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());

    audio.setFileSize(audioFile.getSize());

    try {
      String audioStorageKey = localAudioStorageService.storeAudio(
        user.getId(),
        audio.getId(),
        audioFile
      );
      audio.setStorageKey(audioStorageKey);

      Path audioPath = localAudioStorageService.resolveStorageKey(audioStorageKey);
      // Browsers name the same format differently (audio/x-m4a, audio/mp4), so the extension decides.
      audio.setMimeType(AudioFormats.mimeTypeFor(audioPath));
      audio.setDuration(settleDuration(audioPath));
  
      if (imageCover != null && !imageCover.isEmpty()) {
        String imageCoverStorageKey = localAudioStorageService.storeImageCover(
          user.getId(),
          audio.getId(),
          imageCover
        );
        audio.setCoverMimeType(imageCover.getContentType());
        audio.setCoverFileSize(imageCover.getSize());
        audio.setCoverVersion(1);
        audio.setCoverStorageKey(imageCoverStorageKey);
      }

      if (hasLyricsFile) {
        audio.setLyricStorageKey(localAudioStorageService.storeLyricsFile(user.getId(), audio.getId(), lyricsFile));
        audio.setLyricFileSize(lyricsFile.getSize());
        audio.setLyricVersion(1);
      }
  
      audioRepository.save(audio);
  
      return toAudioResponse(audio);
    } catch (IOException | RuntimeException e) {
      // Roll back filesystem changes
      try {
          localAudioStorageService.deleteAudioDirectory(
              user.getId(),
              audio.getId()
          );
      } catch (RuntimeException cleanupException) {
          // Preserve the original exception
          e.addSuppressed(cleanupException);
      }

      throw e;
    }
  }

  public FetchedAudioResponse fetch(FetchAudioRequest request, User user) throws IOException {
    validationService.validate(request);
    localAudioStorageService.cleanupExpiredTempAudio(Duration.ofMinutes(tempAudioTtlMinutes));

    // Spotify only gives the name of the song. The audio is that of the same song on YouTube.
    PlaylistSong spotifySong = PlaylistLinks.parseSpotifySong(request.getUrl()).map(spotifyReader::readSong).orElse(null);
    String url = spotifySong == null ? request.getUrl() : songMatcher
      .find(spotifySong.getTitle(), spotifySong.getAuthor(), spotifySong.getDuration())
      .orElseThrow(() -> new ApiException(
        ErrorCode.SONG_NOT_FOUND,
        HttpStatus.UNPROCESSABLE_CONTENT, "This song was not found on YouTube"));

    UUID tempId = UUID.randomUUID();
    Path tempDirectory = localAudioStorageService.createTempAudioDirectory(user.getId(), tempId);

    try {
      Path audioPath = ytDlpService.download(url, tempDirectory, request.isWithThumbnail());
      AudioMetadata metadata;
      try {
        metadata = audioMetadataService.read(audioPath);
      } catch (IOException exception) {
        throw new ApiException(
          ErrorCode.UNSUPPORTED_AUDIO_FILE,
          HttpStatus.UNPROCESSABLE_CONTENT,
          "Downloaded file is not a supported audio file",
          exception
        );
      }

      String sourceUrl = SourceUrls.canonicalize(url);
      if (sourceUrl != null) {
        localAudioStorageService.writeTempSourceUrl(user.getId(), tempId, sourceUrl);
      }

      Path thumbnailPath = localAudioStorageService
        .resolveTempThumbnail(user.getId(), tempId)
        .orElse(null);

      return FetchedAudioResponse.builder()
        .tempId(tempId)
        // Spotify's own names are cleaner than those of a video.
        .title(spotifySong != null ? spotifySong.getTitle() : metadata.title() != null ? metadata.title() : "Untitled")
        .author(spotifySong != null ? spotifySong.getAuthor() : metadata.author())
        .album(metadata.album())
        .year(metadata.year())
        .duration(metadata.duration())
        .mimeType(AudioFormats.mimeTypeFor(audioPath))
        .fileSize(Files.size(audioPath))
        .coverMimeType(thumbnailPath == null ? null : coverMimeTypeFor(thumbnailPath))
        .coverFileSize(thumbnailPath == null ? null : Files.size(thumbnailPath))
        .build();
    } catch (IOException | RuntimeException exception) {
      localAudioStorageService.deleteTempDirectory(user.getId(), tempId);
      throw exception;
    }
  }

  @Transactional(rollbackFor = {IOException.class, RuntimeException.class})
  public AudioResponse createFromTemp(CreateAudioFromTempRequest request, User user) throws IOException {
    validationService.validate(request);

    Path tempAudioPath = localAudioStorageService.resolveTempAudio(user.getId(), request.getTempId());
    Path thumbnailPath = localAudioStorageService.resolveTempThumbnail(user.getId(), request.getTempId()).orElse(null);
    long audioSize = Files.size(tempAudioPath);
    long coverSize = thumbnailPath == null ? 0L : Files.size(thumbnailPath);
    storageQuotaService.addUsage(user, audioSize + coverSize);

    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(user);
    audio.setTitle(request.getTitle());
    audio.setType(request.getType());
    audio.setAuthor(request.getAuthor());
    audio.setAlbum(request.getAlbum());
    audio.setYear(request.getYear());
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());
    audio.setMimeType(AudioFormats.mimeTypeFor(tempAudioPath));
    audio.setFileSize(audioSize);
    audio.setSourceUrl(
      localAudioStorageService
        .readTempSourceUrl(user.getId(), request.getTempId())
        .map(SourceUrls::canonicalize)
        .orElse(null)
    );

    try {
      var promotedAudio = localAudioStorageService.promoteTempAudio(
        user.getId(),
        audio.getId(),
        request.getTempId()
      );
      audio.setStorageKey(promotedAudio.audioStorageKey());

      if (promotedAudio.coverStorageKey() == null && coverSize > 0) {
        storageQuotaService.removeUsage(user, coverSize);
      }

      Path audioPath = localAudioStorageService.resolveStorageKey(promotedAudio.audioStorageKey());
      audio.setDuration(settleDuration(audioPath));

      if (promotedAudio.coverStorageKey() != null) {
        Path coverPath = localAudioStorageService.resolveStorageKey(promotedAudio.coverStorageKey());
        audio.setCoverStorageKey(promotedAudio.coverStorageKey());
        audio.setCoverMimeType(coverMimeTypeFor(coverPath));
        audio.setCoverFileSize(Files.size(coverPath));
        audio.setCoverVersion(1);
      }

      audioRepository.save(audio);

      return toAudioResponse(audio);
    } catch (IOException | RuntimeException exception) {
      localAudioStorageService.deleteTempDirectory(user.getId(), request.getTempId());
      try {
        localAudioStorageService.deleteAudioDirectory(user.getId(), audio.getId());
      } catch (RuntimeException cleanupException) {
        exception.addSuppressed(cleanupException);
      }

      throw exception;
    }
  }

  /**
   * The length of a stored file, after writing it into the file when players would have to guess it. The few
   * bytes that adds are not charged to the user: the file size stays what they uploaded.
   */
  private int settleDuration(Path audioPath) throws IOException {
    try {
      audioMetadataService.writeMissingDuration(audioPath);
    } catch (IOException exception) {
      // The file is as it was uploaded, which is good enough to play.
      logger.warn("Could not write the length into {}", audioPath, exception);
    }
    return audioMetadataService.getDurationInSeconds(audioPath);
  }

  /**
   * Points an audio at a smaller file with the same recording and gives the saved space back to its owner.
   * Returns {@code false}, changing nothing, when the audio was deleted or got another file in the meantime.
   * Leaves updated_at alone: nothing the user entered has changed.
   */
  @Transactional(rollbackFor = {IOException.class, RuntimeException.class})
  public boolean replaceFile(UUID audioId, String oldStorageKey, String newStorageKey) throws IOException {
    Audio audio = audioRepository.findById(audioId).orElse(null);
    if (audio == null || !audio.getStorageKey().equals(oldStorageKey)) {
      return false;
    }

    Path file = localAudioStorageService.resolveStorageKey(newStorageKey);
    long size = Files.size(file);
    storageQuotaService.removeUsage(audio.getUser(), audio.getFileSize() - size);

    audio.setStorageKey(newStorageKey);
    audio.setMimeType(AudioFormats.mimeTypeFor(file));
    audio.setFileSize(size);
    audio.setDuration(audioMetadataService.getDurationInSeconds(file));
    audioRepository.save(audio);

    return true;
  }

  private String coverMimeTypeFor(Path coverPath) {
    String filename = coverPath.getFileName().toString().toLowerCase(Locale.ROOT);
    if (filename.endsWith(".png")) {
      return "image/png";
    }
    if (filename.endsWith(".webp")) {
      return "image/webp";
    }
    return "image/jpeg";
  }

  @Transactional(readOnly = true)
  public AudioResponse get(UUID audioId, User user) {
    Audio audio = audioRepository.findByIdAndUser(audioId, user).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    AudioResponse audioResponse = toAudioResponse(audio);
    audioResponse.setSignedUrl(localAudioStorageService.createSignedUrl(audio.getId(), "audio", Duration.ofMinutes(60)));
    
    return audioResponse;
  }

  @Transactional(rollbackFor = {IOException.class, RuntimeException.class})
  public AudioResponse update(UUID audioId, UpdateAudioRequest request, User user) throws IOException {
    Audio audio = audioRepository.findByIdAndUser(audioId, user).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    validationService.validate(request);

    // An automatic lyrics match was made from the old title/artist; it is likely wrong now.
    // A match the user picked themselves stays.
    boolean lyricsKeysChanged =
      !Objects.equals(audio.getTitle(), request.getTitle())
        || !Objects.equals(audio.getAuthor(), request.getAuthor());
    if (lyricsKeysChanged && !audio.isLyricsPinned()) {
      audio.setLrclibId(null);
    }

    audio.setTitle(request.getTitle());
    audio.setType(request.getType());
    audio.setAuthor(request.getAuthor());
    audio.setAlbum(request.getAlbum());
    audio.setYear(request.getYear());
    audio.setUpdatedAt(LocalDateTime.now());

    MultipartFile imageCover = request.getImageCover();
    if (imageCover != null && !imageCover.isEmpty()) {
      long previousCoverSize = audio.getCoverFileSize() == null ? 0L : audio.getCoverFileSize();
      long sizeDelta = imageCover.getSize() - previousCoverSize;
      if (sizeDelta > 0) {
        storageQuotaService.addUsage(user, sizeDelta);
      } else if (sizeDelta < 0) {
        storageQuotaService.removeUsage(user, -sizeDelta);
      }

      if (audio.getCoverStorageKey() != null) {
        localAudioStorageService.delete(audio.getCoverStorageKey());
      }
      String imageCoverStorageKey = localAudioStorageService.storeImageCover(
        user.getId(),
        audio.getId(),
        imageCover
      );
      audio.setCoverMimeType(imageCover.getContentType());
      audio.setCoverFileSize(imageCover.getSize());
      audio.setCoverVersion(audio.getCoverVersion() != null ? audio.getCoverVersion() + 1 : 1);
      audio.setCoverStorageKey(imageCoverStorageKey);
    }

    Audio updatedAudio = audioRepository.save(audio);
    
    return toAudioResponse(updatedAudio);
  }

  /**
   * Stores which LRCLIB record holds the lyrics. Leaves updated_at alone: lyrics are a reference
   * the player resolves, not an edit of the audio itself.
   */
  @Transactional
  public AudioResponse updateLyrics(UUID audioId, UpdateLyricsRequest request, User user) {
    Audio audio = audioRepository.findByIdAndUser(audioId, user).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    validationService.validate(request);

    audio.setLrclibId(request.getLrclibId());
    audio.setLyricsPinned(request.isPinned());

    return toAudioResponse(audioRepository.save(audio));
  }

  @Transactional
  public AudioResponse removeCover(UUID audioId, User user) {
    Audio audio = audioRepository.findByIdAndUser(audioId, user).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    if (audio.getCoverStorageKey() == null) {
      return toAudioResponse(audio);
    }

    localAudioStorageService.delete(audio.getCoverStorageKey());
    storageQuotaService.removeUsage(user, audio.getCoverFileSize() == null ? 0L : audio.getCoverFileSize());

    audio.setCoverStorageKey(null);
    audio.setCoverMimeType(null);
    audio.setCoverFileSize(null);
    audio.setCoverVersion(null);
    audio.setUpdatedAt(LocalDateTime.now());

    return toAudioResponse(audioRepository.save(audio));
  }

  /** Adds or replaces the user's own lyrics file (.lrc or .txt). Leaves updated_at alone, like updateLyrics. */
  @Transactional(rollbackFor = {IOException.class, RuntimeException.class})
  public AudioResponse setLyricsFile(UUID audioId, MultipartFile lyricsFile, User user) throws IOException {
    Audio audio = audioRepository.findByIdAndUser(audioId, user).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    localAudioStorageService.validateLyricsFile(lyricsFile);

    long previousSize = audio.getLyricFileSize() == null ? 0L : audio.getLyricFileSize();
    long sizeDelta = lyricsFile.getSize() - previousSize;
    if (sizeDelta > 0) {
      storageQuotaService.addUsage(user, sizeDelta);
    } else if (sizeDelta < 0) {
      storageQuotaService.removeUsage(user, -sizeDelta);
    }

    audio.setLyricStorageKey(localAudioStorageService.storeLyricsFile(user.getId(), audio.getId(), lyricsFile));
    audio.setLyricFileSize(lyricsFile.getSize());
    audio.setLyricVersion(audio.getLyricVersion() == null ? 1 : audio.getLyricVersion() + 1);

    return toAudioResponse(audioRepository.save(audio));
  }

  @Transactional
  public AudioResponse removeLyricsFile(UUID audioId, User user) {
    Audio audio = audioRepository.findByIdAndUser(audioId, user).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    if (audio.getLyricStorageKey() == null) {
      return toAudioResponse(audio);
    }

    localAudioStorageService.delete(audio.getLyricStorageKey());
    storageQuotaService.removeUsage(user, audio.getLyricFileSize() == null ? 0L : audio.getLyricFileSize());

    audio.setLyricStorageKey(null);
    audio.setLyricFileSize(null);
    // Keeps counting up so a client never mistakes a later file for an older cached one.
    audio.setLyricVersion(audio.getLyricVersion() == null ? 1 : audio.getLyricVersion() + 1);

    return toAudioResponse(audioRepository.save(audio));
  }

  @Transactional(readOnly = true)
  public LyricsFileResponse getLyricsFile(UUID audioId, User user) throws IOException {
    Audio audio = audioRepository.findByIdAndUser(audioId, user).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    if (audio.getLyricStorageKey() == null) {
      throw new ApiException(ErrorCode.LYRICS_NOT_FOUND, HttpStatus.NOT_FOUND, "Lyrics file not found");
    }

    return LyricsFileResponse.builder()
      .content(localAudioStorageService.readLyricsFile(audio.getLyricStorageKey()))
      .version(audio.getLyricVersion())
      .build();
  }

  @Transactional
  public void delete(UUID audioId, User user) {
    Audio audio = audioRepository.findByIdAndUser(audioId, user).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    localAudioStorageService.deleteAudioDirectory(user.getId(), audio.getId());

    long deletedSize = audio.getFileSize()
      + (audio.getCoverFileSize() == null ? 0L : audio.getCoverFileSize())
      + (audio.getLyricFileSize() == null ? 0L : audio.getLyricFileSize());
    storageQuotaService.removeUsage(user, deletedSize);

    audioRepository.delete(audio);
  }

  @Transactional(readOnly = true)
  public AudioCoverResponse getCover(UUID audioId, User user) {
    Audio audio = audioRepository.findByIdAndUser(audioId, user).orElseThrow(() -> new ApiException(ErrorCode.AUDIO_NOT_FOUND, HttpStatus.NOT_FOUND, "Audio not found"));

    AudioCoverResponse audioCoverResponse = new AudioCoverResponse();
    audioCoverResponse.setId(audio.getId());
    audioCoverResponse.setCoverVersion(audio.getCoverVersion());
    audioCoverResponse.setMimeType(audio.getCoverMimeType());
    audioCoverResponse.setFileSize(audio.getCoverFileSize());
    audioCoverResponse.setSignedUrl(localAudioStorageService.createSignedUrl(audio.getId(), "cover", Duration.ofMinutes(60)));

    return audioCoverResponse;
  }

  @Transactional(readOnly = true)
  public List<AudioResponse> list(User user) {
    List<Audio> audioList = audioRepository.findByUser(user);
    List<AudioResponse> audioResponses = audioList.stream().map(this::toAudioResponse).toList();
    return audioResponses;
  }
}
