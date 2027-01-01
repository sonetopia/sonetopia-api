package com.sonetopia.service;

import com.sonetopia.model.ErrorCode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.audio.mp4.EncoderType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriComponentsBuilder;

import com.sonetopia.entity.Audio;
import com.sonetopia.repository.AudioRepository;

@Service 
public class LocalAudioStorageService implements AudioStorageService {

  private static final String TEMP_DIRECTORY = "temp";
  private static final String TEMP_SOURCE_URL_FILE = "source-url.txt";
  private static final long MAX_COVER_BYTES = 1024L * 1024;
  public static final long MAX_LYRICS_BYTES = 256L * 1024;
  private static final Set<String> LYRICS_EXTENSIONS = Set.of("lrc", "txt");

  private final Path rootLocation;

  @Value("${spring.storage.signed-url-secret}")
  private String signedUrlSecret;

  @Autowired 
  private AudioRepository audioRepository;

  public LocalAudioStorageService(@Value("${spring.storage.audio-path}") String audioPath) {
    this.rootLocation = Paths.get(audioPath).toAbsolutePath().normalize();
  }

  @Override
  public String storeAudio(UUID userId, UUID audioId, MultipartFile audioFile) throws IOException {

    String extension = getExtension(audioFile.getOriginalFilename());
    String storageKey = "users/" + userId + "/audio/" + audioId + "/audio." + extension;
    Path destination = resolveStorageKey(storageKey);

    Files.createDirectories(destination.getParent());
    try (var inputStream = audioFile.getInputStream()) {
      Files.copy(inputStream, destination, StandardCopyOption.REPLACE_EXISTING);
    } catch (Exception e) {
      throw new IOException("Failed to store audio file", e);
    }

    try {
      AudioFile parsedAudio = AudioFileIO.read(destination.toFile());
      if (parsedAudio.getAudioHeader() == null) {
        throw new IOException("Invalid or unsupported audio file");
      }
      // An .m4a can also hold Apple Lossless or a protected track, which most browsers cannot play.
      if (extension.equals("m4a")
          && !EncoderType.AAC.getDescription().equals(parsedAudio.getAudioHeader().getEncodingType())) {
        throw new ApiException(
          ErrorCode.UNSUPPORTED_M4A,
          HttpStatus.UNPROCESSABLE_CONTENT,
          "Only M4A files with AAC audio are supported, not Apple Lossless or protected ones"
        );
      }
    } catch (Exception e) {
      try {
        Files.deleteIfExists(destination);
      } catch (IOException cleanupException) {
        e.addSuppressed(cleanupException);
      }

      if (e instanceof ApiException rejection) {
        throw rejection;
      }
      throw new ApiException(
        ErrorCode.UNSUPPORTED_AUDIO_FILE,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Invalid or unsupported audio file",
        e
      );
    }

    return storageKey;
  }

  @Override
  public String storeImageCover(UUID userId, UUID audioId, MultipartFile imageCover) throws IOException {

    String extension = getExtension(imageCover.getOriginalFilename());
    String storageKey = "users/" + userId + "/audio/" + audioId + "/cover." + extension;
    writeImageCover(storageKey, imageCover);

    return storageKey;
  }

  public String storePlaylistCover(UUID userId, UUID playlistId, MultipartFile imageCover) throws IOException {
    String extension = getExtension(imageCover.getOriginalFilename());
    String storageKey = "users/" + userId + "/playlists/" + playlistId + "." + extension;
    writeImageCover(storageKey, imageCover);

    return storageKey;
  }

  private void writeImageCover(String storageKey, MultipartFile imageCover) throws IOException {
    Path destination = resolveStorageKey(storageKey);

    Files.createDirectories(destination.getParent());
    try (var inputStream = imageCover.getInputStream()) {
      Files.copy(inputStream, destination, StandardCopyOption.REPLACE_EXISTING);
    } catch (Exception e) {
      throw new IOException("Failed to store image cover", e);
    }
  }

  /**
   * Rejects anything that is not a small UTF-8 text file named *.lrc or *.txt. Call it before
   * charging the quota or writing anything.
   */
  public void validateLyricsFile(MultipartFile lyricsFile) throws IOException {
    if (lyricsFile == null || lyricsFile.isEmpty()) {
      throw new ApiException(ErrorCode.LYRICS_FILE_EMPTY, HttpStatus.BAD_REQUEST, "Lyrics file is empty");
    }
    if (lyricsFile.getSize() > MAX_LYRICS_BYTES) {
      throw new ApiException(
        ErrorCode.LYRICS_FILE_TOO_LARGE,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Lyrics file must not exceed " + (MAX_LYRICS_BYTES / 1024) + " KiB"
      );
    }

    String name = lyricsFile.getOriginalFilename();
    String extension = name != null && name.contains(".")
      ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)
      : null;
    if (extension == null || !LYRICS_EXTENSIONS.contains(extension)) {
      throw new ApiException(
        ErrorCode.LYRICS_FILE_TYPE,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Lyrics file must be a .lrc or .txt file"
      );
    }

    decodeLyrics(lyricsFile.getBytes());
  }

  /** Stores the lyrics file; always as lyrics.lrc, replacing the previous one. */
  public String storeLyricsFile(UUID userId, UUID audioId, MultipartFile lyricsFile) throws IOException {
    validateLyricsFile(lyricsFile);

    String storageKey = "users/" + userId + "/audio/" + audioId + "/lyrics.lrc";
    Path destination = resolveStorageKey(storageKey);

    Files.createDirectories(destination.getParent());
    try (var inputStream = lyricsFile.getInputStream()) {
      Files.copy(inputStream, destination, StandardCopyOption.REPLACE_EXISTING);
    } catch (Exception e) {
      throw new IOException("Failed to store lyrics file", e);
    }

    return storageKey;
  }

  public String readLyricsFile(String storageKey) throws IOException {
    return decodeLyrics(Files.readAllBytes(resolveStorageKey(storageKey)));
  }

  private String decodeLyrics(byte[] bytes) {
    try {
      String text = StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString();
      if (text.indexOf('\0') >= 0) {
        throw new CharacterCodingException();
      }
      return text;
    } catch (CharacterCodingException e) {
      throw new ApiException(
        ErrorCode.LYRICS_FILE_ENCODING,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Lyrics file must be UTF-8 text",
        e
      );
    }
  }

  public Path createTempAudioDirectory(UUID userId, UUID tempId) throws IOException {
    Path directory = tempDirectory(userId, tempId);
    Files.createDirectories(directory);
    return directory;
  }

  /** Remembers where a fetched audio came from, so it can be saved with the audio later. */
  public void writeTempSourceUrl(UUID userId, UUID tempId, String sourceUrl) throws IOException {
    Files.writeString(
      tempDirectory(userId, tempId).resolve(TEMP_SOURCE_URL_FILE),
      sourceUrl,
      StandardCharsets.UTF_8
    );
  }

  public Optional<String> readTempSourceUrl(UUID userId, UUID tempId) {
    Path file = tempDirectory(userId, tempId).resolve(TEMP_SOURCE_URL_FILE);
    if (!Files.isRegularFile(file)) {
      return Optional.empty();
    }

    try {
      String value = Files.readString(file, StandardCharsets.UTF_8).trim();
      return value.isEmpty() ? Optional.empty() : Optional.of(value);
    } catch (IOException exception) {
      return Optional.empty();
    }
  }

  public Path resolveTempAudio(UUID userId, UUID tempId) {
    Path directory = tempDirectory(userId, tempId);
    if (!Files.isDirectory(directory)) {
      throw new ApiException(ErrorCode.TEMP_AUDIO_EXPIRED, HttpStatus.NOT_FOUND, "Temporary audio not found");
    }

    try (Stream<Path> files = Files.list(directory)) {
      return files
        .filter(Files::isRegularFile)
        .filter(AudioFormats::isAudioFile)
        .findFirst()
        .orElseThrow(() -> new ApiException(ErrorCode.TEMP_AUDIO_EXPIRED, HttpStatus.NOT_FOUND, "Temporary audio not found"));
    } catch (IOException exception) {
      throw new ApiException(ErrorCode.TEMP_AUDIO_EXPIRED, HttpStatus.NOT_FOUND, "Temporary audio not found", exception);
    }
  }

  public Optional<Path> resolveTempThumbnail(UUID userId, UUID tempId) {
    Path directory = tempDirectory(userId, tempId);
    if (!Files.isDirectory(directory)) {
      return Optional.empty();
    }

    try (Stream<Path> files = Files.list(directory)) {
      return files
        .filter(Files::isRegularFile)
        .filter(this::isUsableThumbnail)
        .findFirst();
    } catch (IOException exception) {
      return Optional.empty();
    }
  }

  public PromotedAudio promoteTempAudio(UUID userId, UUID audioId, UUID tempId) throws IOException {
    String storageKey = moveIntoLibrary(userId, audioId, resolveTempAudio(userId, tempId));

    String coverStorageKey = promoteTempThumbnail(userId, audioId, tempId);

    deleteTempDirectory(userId, tempId);

    return new PromotedAudio(storageKey, coverStorageKey);
  }

  /** Moves an audio file to its place in the library and returns its storage key. */
  public String moveIntoLibrary(UUID userId, UUID audioId, Path source) throws IOException {
    String extension = getExtension(source.getFileName().toString());
    String storageKey = "users/" + userId + "/audio/" + audioId + "/audio." + extension;
    Path destination = resolveStorageKey(storageKey);

    Files.createDirectories(destination.getParent());
    Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);

    return storageKey;
  }

  public record PromotedAudio(String audioStorageKey, String coverStorageKey) {}

  private String promoteTempThumbnail(UUID userId, UUID audioId, UUID tempId) {
    return resolveTempThumbnail(userId, tempId)
      .map(thumbnail -> {
        Path destination = null;
        try {
          String coverExtension = getExtension(thumbnail.getFileName().toString());
          String key = "users/" + userId + "/audio/" + audioId + "/cover." + coverExtension;
          destination = resolveStorageKey(key);
          Files.move(thumbnail, destination, StandardCopyOption.REPLACE_EXISTING);
          return key;
        } catch (IOException | RuntimeException exception) {
          if (destination != null) {
            try {
              Files.deleteIfExists(destination);
            } catch (IOException ignored) {
              // The next cleanup pass can retry.
            }
          }
          return null;
        }
      })
      .orElse(null);
  }

  public void deleteTempDirectory(UUID userId, UUID tempId) {
    Path directory = tempDirectory(userId, tempId);
    try {
      deleteDirectory(directory);
    } catch (RuntimeException ignored) {
      // Temporary files are also removed by the TTL cleanup.
    }
  }

  public void cleanupExpiredTempAudio(Duration ttl) {
    Path tempRoot = tempRoot();
    if (!Files.isDirectory(tempRoot)) {
      return;
    }

    Instant cutoff = Instant.now().minus(ttl);
    try (Stream<Path> users = Files.list(tempRoot)) {
      users.filter(Files::isDirectory).forEach(userDirectory -> {
        try (Stream<Path> temps = Files.list(userDirectory)) {
          temps.filter(Files::isDirectory).forEach(tempDirectory -> {
            try {
              if (Files.getLastModifiedTime(tempDirectory).toInstant().isBefore(cutoff)) {
                deleteDirectory(tempDirectory);
              }
            } catch (IOException | RuntimeException ignored) {
              // Keep the stale directory; the next cleanup pass can retry.
            }
          });
        } catch (IOException ignored) {
          // Keep the stale user directory; the next cleanup pass can retry.
        }
      });
    } catch (IOException ignored) {
      // Temporary cleanup must not block an import.
    }
  }

  @Override 
  public Resource load(String storageKey) {
    Path filePath = resolveStorageKey(storageKey);
    try {
      return new UrlResource(filePath.toUri());
    } catch (IOException e) {
      throw new RuntimeException("Failed to load file: " + storageKey, e);
    }
  }

  @Override
  public void delete(String storageKey) {
    Path filePath = resolveStorageKey(storageKey);
    try {
      Files.deleteIfExists(filePath);
    } catch (IOException e) {
      throw new RuntimeException("Failed to delete file: " + storageKey, e);
    }
  }

  @Override
  public String createSignedUrl(UUID id, String type, Duration expiration) {
    String basePath = switch (type) {
      case "audio" -> "/api/v1/media/audio";
      case "cover" -> "/api/v1/media/cover";
      case "playlist-cover" -> "/api/v1/media/playlist-cover";
      default -> throw new IllegalArgumentException("Invalid type. Must be 'audio', 'cover' or 'playlist-cover'.");
    };

    if (!type.equals("playlist-cover") && !audioRepository.existsById(id)) {
      throw new RuntimeException("Audio not found");
    }

    Long expirationTime = Instant.now().plus(expiration).getEpochSecond();

    String payload = id + ":" + type + ":" + expirationTime;
    String signature = generateSignature(payload);

    return UriComponentsBuilder.fromPath(basePath)
        .queryParam("id", id)
        .queryParam("expires", expirationTime)
        .queryParam("signature", signature)
        .build()
        .toUriString();
  }

  @Override
  public Boolean validateSignedUrl(UUID id, String type, Long expires, String signature) {
    if (Instant.now().getEpochSecond() > expires) {
      return false;
    }

    String payload = id + ":" + type + ":" + expires;
    String expectedSignature = generateSignature(payload);

    return expectedSignature.equals(signature);
  }

  public Boolean deleteAudioDirectory(UUID userId, UUID audioId) {
    Path directory = rootLocation
      .resolve("users")
      .resolve(userId.toString())
      .resolve("audio")
      .resolve(audioId.toString())
      .normalize();

    if (!directory.startsWith(rootLocation.normalize())) {
      throw new IllegalArgumentException("Invalid directory path");
    }

    return deleteDirectory(directory);
  }

  public void deleteUserDirectory(UUID userId) {
    Path userDirectory = rootLocation
      .resolve("users")
      .resolve(userId.toString())
      .normalize();

    if (!userDirectory.startsWith(rootLocation)) {
      throw new IllegalArgumentException("Invalid user directory path");
    }
    deleteDirectory(userDirectory);

    Path tempUserDirectory = tempRoot()
      .resolve(userId.toString())
      .normalize();

    if (!tempUserDirectory.startsWith(tempRoot())) {
      throw new IllegalArgumentException("Invalid temporary user directory path");
    }
    deleteDirectory(tempUserDirectory);
  }

  private Path tempRoot() {
    return rootLocation.resolve(TEMP_DIRECTORY).normalize();
  }

  private Path tempDirectory(UUID userId, UUID tempId) {
    Path directory = tempRoot().resolve(userId.toString()).resolve(tempId.toString()).normalize();
    if (!directory.startsWith(tempRoot())) {
      throw new IllegalArgumentException("Invalid temporary path");
    }
    return directory;
  }

  private boolean isUsableThumbnail(Path file) {
    try {
      return isImageFile(file) && Files.size(file) <= MAX_COVER_BYTES;
    } catch (IOException exception) {
      return false;
    }
  }

  private static boolean isImageFile(Path file) {
    String filename = file.getFileName().toString().toLowerCase(Locale.ROOT);
    return filename.endsWith(".jpg") || filename.endsWith(".jpeg") || filename.endsWith(".png")
      || filename.endsWith(".webp") || filename.endsWith(".jfif");
  }

  private boolean deleteDirectory(Path directory) {
    if (!Files.exists(directory)) {
      return false;
    }

    try {
      Files.walkFileTree(directory, new SimpleFileVisitor<>() {
        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
          Files.delete(file);
          return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
          if (exc != null) {
            throw exc;
          }

          Files.delete(dir);
          return FileVisitResult.CONTINUE;
        }
      });

      return true;
    } catch (IOException e) {
      throw new RuntimeException("Failed to delete directory: " + directory, e);
    }
  }

  public Path resolveStorageKey(String storageKey) {
    if (storageKey == null || storageKey.isEmpty()) {
      throw new IllegalArgumentException("Storage key must not be empty");
    }

    Path filePath = rootLocation.resolve(storageKey).normalize();
    if (!filePath.startsWith(rootLocation)) {
      throw new IllegalArgumentException("Invalid storage key");
    }
    return filePath;
  }

  private String generateSignature(String payload) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      SecretKeySpec secretKeySpec = new SecretKeySpec(signedUrlSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
      
      mac.init(secretKeySpec);

      byte[] hash = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
      
      return HexFormat.of().formatHex(hash);

    } catch (Exception e) {
      throw new RuntimeException("Failed to generate signature", e);
    }
  }

  private String getExtension(String filename) {
    if (filename == null || !filename.contains(".")) {
      throw new IllegalArgumentException("Invalid file name");
    }

    return filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
  }
}
