package com.sonetopia.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

import com.sonetopia.entity.Audio;
import com.sonetopia.entity.User;
import com.sonetopia.model.AuthResponse;
import com.sonetopia.model.CreateAudioFromTempRequest;
import com.sonetopia.model.FetchAudioRequest;
import com.sonetopia.model.LoginRequest;
import com.sonetopia.model.WebResponse;
import com.sonetopia.model.AudioResponse;
import com.sonetopia.repository.AudioRepository;
import com.sonetopia.repository.UserRepository;
import com.sonetopia.service.AudioMetadataService;
import com.sonetopia.service.LocalAudioStorageService;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc 
public class AudioControllerTest {

  @Autowired 
  private MockMvc mockMvc;

  @Autowired 
  private AudioRepository audioRepository;

  @Autowired 
  private UserRepository userRepository;

  @Autowired 
  private ObjectMapper objectMapper;

  @Autowired
  private PasswordEncoder passwordEncoder;

  @Autowired
  private LocalAudioStorageService localAudioStorageService;

  @Autowired
  private AudioMetadataService audioMetadataService;

  private String accessToken;

  @BeforeEach 
  void setUp() throws Exception {
    audioRepository.deleteAll();
    userRepository.deleteAll();

    User user = new User();
    user.setUsername("test");
    user.setName("Test User");
    user.setEmail("test@gmail.com");
    user.setPassword(passwordEncoder.encode("test"));
    user.setStorageUsed(0L);
    user.setIsAdmin(true);
    user.setEmailVerifiedAt(LocalDateTime.now());
    user.setCreatedAt(LocalDateTime.now());
    user.setUpdatedAt(LocalDateTime.now());

    userRepository.save(user);

    accessToken = obtainAccessToken();
  }

  @Test 
  void testCreateAudioSuccess() throws Exception {
    MockMultipartFile audioFile;
    try (InputStream inputStream = new ClassPathResource(
      "audio/sempurna.mp3"
    ).getInputStream()) {
      audioFile = new MockMultipartFile(
        "audioFile",
        "sempurna.mp3",
        "audio/mpeg",
        inputStream
      );
    }

    MockMultipartFile imageCover = new MockMultipartFile(
        "imageCover",
        "test-cover.jpg",
        "image/jpeg",
        "Test image content".getBytes()
    );

    String responseJson = perform(
      multipart("/api/v1/audio")
        .file(audioFile)
        .file(imageCover)
        .param("title", "Test Audio")
        .param("author", "Test Author")
        .param("album", "Test Album")
        .param("year", "2023")
      )
      .andExpect(status().isOk())
      .andReturn()
      .getResponse()
      .getContentAsString();

    WebResponse<AudioResponse> webResponse = objectMapper.readValue(responseJson, new TypeReference<WebResponse<AudioResponse>>() {});

    assertNotNull(webResponse);
    assertNotNull(webResponse.getData());
    assertEquals("Test Audio", webResponse.getData().getTitle());
    assertEquals("Test Author", webResponse.getData().getAuthor());
    assertEquals("Test Album", webResponse.getData().getAlbum());
    assertEquals((short)2023, webResponse.getData().getYear());
    assertNotNull(webResponse.getData().getDuration());

    List<Audio> audio = audioRepository.findAll();
    assertEquals(1, audio.size());
    Audio savedAudio = audio.get(0);
    assertEquals("Test Audio", savedAudio.getTitle());
    assertEquals("Test Author", savedAudio.getAuthor());
    assertEquals("Test Album", savedAudio.getAlbum());
    assertEquals((short)2023, savedAudio.getYear());
    assertNotNull(savedAudio.getDuration());
  }

  @Test 
  void testCreateAudioValidationError() throws Exception {
    MockMultipartFile audioFile = new MockMultipartFile(
        "audioFile",
        "test-audio.mp3",
        "audio/mpeg",
        "Test audio content".getBytes()
    );

    perform(
      multipart("/api/v1/audio")
        .file(audioFile)
        .param("title", "") // Empty title to trigger validation error
      ).andExpectAll(
        status().isBadRequest()
      ).andDo(result -> {
        WebResponse<AudioResponse> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
    
        assertNotNull(webResponse);
        assertNull(webResponse.getData());
        assertNotNull(webResponse.getErrors());
        assertTrue(webResponse.getErrors().contains("Title is required"));
      });
  }

  @Test
  void testCreateAudioInvalidMimeType() throws Exception {
    MockMultipartFile audioFile = new MockMultipartFile(
        "audioFile",
        "test-audio.txt",
        "text/plain", // invalid MIME type
        "Test audio content".getBytes()
    );

    perform(
      multipart("/api/v1/audio")
        .file(audioFile)
        .param("title", "Test Audio")
      ).andExpectAll(
        status().isBadRequest()
      ).andDo(result -> {
        WebResponse<AudioResponse> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
    
        assertNotNull(webResponse);
        assertNull(webResponse.getData());
        assertNotNull(webResponse.getErrors());
        assertTrue(webResponse.getErrors().contains("Unsupported audio MIME type"));
      });
  }

  @Test
  void testCreateAudioInvalidExtension() throws Exception {
    MockMultipartFile audioFile = new MockMultipartFile(
      "audioFile",
      "test-audio.txt", // invalid extension
      "audio/mpeg",
      "Test audio content".getBytes()
    );

    perform(
      multipart("/api/v1/audio")
        .file(audioFile)
        .param("title", "Test Audio")
      ).andExpectAll(
        status().isBadRequest()
      ).andDo(result -> {
        WebResponse<AudioResponse> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
    
        assertNotNull(webResponse);
        assertNull(webResponse.getData());
        assertNotNull(webResponse.getErrors());
        assertTrue(webResponse.getErrors().contains("Unsupported audio file extension"));
      });
  }

  @Test
  void testCreateAudioInvalidContent() throws Exception {
    MockMultipartFile audioFile = new MockMultipartFile(
      "audioFile",
      "test-audio.mp3",
      "audio/mpeg",
      "This is not an audio file".getBytes()
    );

    perform(
      multipart("/api/v1/audio")
        .file(audioFile)
        .param("title", "Test Audio")
      ).andExpectAll(
        status().isUnprocessableContent()
      ).andDo(result -> {
        WebResponse<AudioResponse> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});

        assertNotNull(webResponse);
        assertNull(webResponse.getData());
        assertEquals("Invalid or unsupported audio file", webResponse.getErrors());
      });
  }

  @Test
  void testCreateAudioStoresM4aUnderOneMimeType() throws Exception {
    // Chrome and Safari call it audio/x-m4a, Firefox audio/mp4.
    String responseJson = perform(
      multipart("/api/v1/audio")
        .file(m4aFile("tone.m4a"))
        .param("title", "Test Audio")
      ).andExpect(status().isOk())
      .andReturn()
      .getResponse()
      .getContentAsString();

    WebResponse<AudioResponse> webResponse = objectMapper.readValue(responseJson, new TypeReference<WebResponse<AudioResponse>>() {});

    assertEquals("audio/mp4", webResponse.getData().getMimeType());
    assertEquals(3, webResponse.getData().getDuration());
  }

  @Test
  void testCreateAudioWritesTheLengthIntoAnMp3ThatLacksIt() throws Exception {
    MockMultipartFile upload;
    try (InputStream inputStream = new ClassPathResource("audio/variable-bitrate.mp3").getInputStream()) {
      upload = new MockMultipartFile("audioFile", "variable-bitrate.mp3", "audio/mpeg", inputStream);
    }

    perform(multipart("/api/v1/audio").file(upload).param("title", "Test Audio")).andExpect(status().isOk());

    Audio saved = audioRepository.findAll().get(0);
    assertEquals(8, saved.getDuration());
    Path file = localAudioStorageService.resolveStorageKey(saved.getStorageKey());
    assertFalse(audioMetadataService.isDurationMissing(file));
    // What is added is not charged to the user.
    assertTrue(Files.size(file) > upload.getSize());
    assertEquals(upload.getSize(), saved.getFileSize());
    assertEquals(upload.getSize(), userRepository.findAll().get(0).getStorageUsed());
  }

  @Test
  void testCreateAudioRejectsLosslessM4a() throws Exception {
    String responseJson = perform(
      multipart("/api/v1/audio")
        .file(m4aFile("lossless.m4a"))
        .param("title", "Test Audio")
      ).andExpect(status().isUnprocessableContent())
      .andReturn()
      .getResponse()
      .getContentAsString();

    WebResponse<AudioResponse> webResponse = objectMapper.readValue(responseJson, new TypeReference<WebResponse<AudioResponse>>() {});

    assertTrue(webResponse.getErrors().contains("Apple Lossless"));
    assertTrue(audioRepository.findAll().isEmpty());
  }

  private MockMultipartFile m4aFile(String name) throws Exception {
    try (InputStream inputStream = new ClassPathResource("audio/" + name).getInputStream()) {
      return new MockMultipartFile("audioFile", name, "audio/x-m4a", inputStream);
    }
  }

  @Test
  void testCreateAudioFromTempSuccess() throws Exception {
    User user = userRepository.findByUsername("test").orElseThrow();
    UUID tempId = UUID.randomUUID();
    Path tempDirectory = localAudioStorageService.createTempAudioDirectory(user.getId(), tempId);

    try (InputStream inputStream = new ClassPathResource("audio/sempurna.mp3").getInputStream()) {
      Files.copy(inputStream, tempDirectory.resolve("audio.mp3"));
    }

    CreateAudioFromTempRequest request = CreateAudioFromTempRequest.builder()
      .tempId(tempId)
      .title("Imported Audio")
      .type("music")
      .build();

    String responseJson = perform(
      post("/api/v1/audio")
        .contentType("application/json")
        .content(objectMapper.writeValueAsString(request))
      ).andExpectAll(
        status().isOk()
      ).andReturn()
      .getResponse()
      .getContentAsString();

    WebResponse<AudioResponse> webResponse = objectMapper.readValue(responseJson, new TypeReference<WebResponse<AudioResponse>>() {});

    assertNotNull(webResponse.getData());
    assertEquals("Imported Audio", webResponse.getData().getTitle());
    assertFalse(Files.exists(tempDirectory));

    Audio savedAudio = audioRepository.findById(webResponse.getData().getId()).orElseThrow();
    assertTrue(Files.exists(localAudioStorageService.resolveStorageKey(savedAudio.getStorageKey())));
  }

  @Test
  void testCreateAudioFromTempStoresSourceUrl() throws Exception {
    User user = userRepository.findByUsername("test").orElseThrow();
    UUID tempId = UUID.randomUUID();
    Path tempDirectory = localAudioStorageService.createTempAudioDirectory(user.getId(), tempId);

    try (InputStream inputStream = new ClassPathResource("audio/sempurna.mp3").getInputStream()) {
      Files.copy(inputStream, tempDirectory.resolve("audio.mp3"));
    }
    localAudioStorageService.writeTempSourceUrl(
      user.getId(),
      tempId,
      "https://www.youtube.com/watch?v=9qnqYL0eNNI"
    );

    CreateAudioFromTempRequest request = CreateAudioFromTempRequest.builder()
      .tempId(tempId)
      .title("Imported Audio")
      .type("music")
      .build();

    String responseJson = perform(
      post("/api/v1/audio")
        .contentType("application/json")
        .content(objectMapper.writeValueAsString(request))
      ).andExpect(status().isOk())
      .andReturn()
      .getResponse()
      .getContentAsString();

    WebResponse<AudioResponse> webResponse = objectMapper.readValue(responseJson, new TypeReference<WebResponse<AudioResponse>>() {});

    Audio savedAudio = audioRepository.findById(webResponse.getData().getId()).orElseThrow();
    assertEquals("https://www.youtube.com/watch?v=9qnqYL0eNNI", savedAudio.getSourceUrl());
    assertFalse(Files.exists(tempDirectory));
  }

  @Test
  void testCreateAudioFromTempWithoutSourceUrlLeavesItEmpty() throws Exception {
    User user = userRepository.findByUsername("test").orElseThrow();
    UUID tempId = UUID.randomUUID();
    Path tempDirectory = localAudioStorageService.createTempAudioDirectory(user.getId(), tempId);

    try (InputStream inputStream = new ClassPathResource("audio/sempurna.mp3").getInputStream()) {
      Files.copy(inputStream, tempDirectory.resolve("audio.mp3"));
    }

    CreateAudioFromTempRequest request = CreateAudioFromTempRequest.builder()
      .tempId(tempId)
      .title("Imported Audio")
      .type("music")
      .build();

    String responseJson = perform(
      post("/api/v1/audio")
        .contentType("application/json")
        .content(objectMapper.writeValueAsString(request))
      ).andExpect(status().isOk())
      .andReturn()
      .getResponse()
      .getContentAsString();

    WebResponse<AudioResponse> webResponse = objectMapper.readValue(responseJson, new TypeReference<WebResponse<AudioResponse>>() {});

    assertNull(audioRepository.findById(webResponse.getData().getId()).orElseThrow().getSourceUrl());
  }

  @Test
  void testCreateAudioFromTempWithThumbnail() throws Exception {
    User user = userRepository.findByUsername("test").orElseThrow();
    UUID tempId = UUID.randomUUID();
    Path tempDirectory = localAudioStorageService.createTempAudioDirectory(user.getId(), tempId);

    try (InputStream inputStream = new ClassPathResource("audio/sempurna.mp3").getInputStream()) {
      Files.copy(inputStream, tempDirectory.resolve("audio.mp3"));
    }
    Files.write(tempDirectory.resolve("audio.jpg"), "fake-thumbnail".getBytes());

    CreateAudioFromTempRequest request = CreateAudioFromTempRequest.builder()
      .tempId(tempId)
      .title("Imported Audio with Cover")
      .type("music")
      .build();

    String responseJson = perform(
      post("/api/v1/audio")
        .contentType("application/json")
        .content(objectMapper.writeValueAsString(request))
      ).andExpectAll(
        status().isOk()
      ).andReturn()
      .getResponse()
      .getContentAsString();

    WebResponse<AudioResponse> webResponse = objectMapper.readValue(responseJson, new TypeReference<WebResponse<AudioResponse>>() {});
    assertNotNull(webResponse.getData());
    assertEquals(1, webResponse.getData().getCoverVersion());
    assertFalse(Files.exists(tempDirectory));

    Audio savedAudio = audioRepository.findById(webResponse.getData().getId()).orElseThrow();
    assertEquals("image/jpeg", savedAudio.getCoverMimeType());
    assertEquals(14L, savedAudio.getCoverFileSize());
    assertTrue(Files.exists(localAudioStorageService.resolveStorageKey(savedAudio.getCoverStorageKey())));
  }

  @Test
  void testFetchAudioRequestAcceptsWithThumbnailOption() throws Exception {
    FetchAudioRequest request = objectMapper.readValue(
      "{\"url\":\"https://example.com/video\",\"with_thumbnail\":true}",
      FetchAudioRequest.class
    );

    assertTrue(request.isWithThumbnail());
  }

  @Test
  void testCreateAudioInvalidImageCover() throws Exception {
    MockMultipartFile audioFile = new MockMultipartFile(
      "audioFile",
      "test-audio.mp3",
      "audio/mpeg",
      "Test audio content".getBytes()
    );

    MockMultipartFile imageCover = new MockMultipartFile(
      "imageCover",
      "test-image.txt",
      "text/plain",
      "Test image content".getBytes()
    );

    perform(
      multipart("/api/v1/audio")
        .file(audioFile)
        .file(imageCover)
        .param("title", "Test Audio")
      ).andExpectAll(
        status().isBadRequest()
      ).andDo(result -> {
        WebResponse<AudioResponse> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
    
        assertNotNull(webResponse);
        assertNull(webResponse.getData());
        assertNotNull(webResponse.getErrors());
        assertTrue(webResponse.getErrors().contains("Unsupported image cover MIME type"));
      });
  }

  @Test
  void testGetAudioSuccess() throws Exception {
    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(userRepository.findByUsername("test").orElseThrow());
    audio.setTitle("Test Audio");
    audio.setStorageKey("random-string");
    audio.setMimeType("audio/mpeg");
    audio.setFileSize(1024L);
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());
    audioRepository.save(audio);

    perform(get("/api/v1/audio/" + audio.getId()))
      .andExpectAll(
        status().isOk()
      ).andDo(getResult -> {
        WebResponse<AudioResponse> getWebResponse = objectMapper.readValue(getResult.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
    
        assertNotNull(getWebResponse);
        assertNotNull(getWebResponse.getData());
        assertEquals(audio.getId(), getWebResponse.getData().getId());
        assertEquals("Test Audio", getWebResponse.getData().getTitle());
        assertNotNull(getWebResponse.getData().getSignedUrl());
      });
  }

  @Test
  void testGetAudioNotFound() throws Exception {
    UUID nonExistentAudioId = UUID.randomUUID();

    perform(get("/api/v1/audio/" + nonExistentAudioId))
      .andExpectAll(
        status().isNotFound()
      ).andDo(result -> {
        WebResponse<AudioResponse> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
    
        assertNotNull(webResponse);
        assertNull(webResponse.getData());
        assertNotNull(webResponse.getErrors());
        assertTrue(webResponse.getErrors().contains("Audio not found"));
      });
  }

  @Test
  void testUpdateAudioSuccess() throws Exception {
    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(userRepository.findByUsername("test").orElseThrow());
    audio.setTitle("Test Audio");
    audio.setStorageKey("random-string");
    audio.setMimeType("audio/mpeg");
    audio.setFileSize(1024L);
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());
    audioRepository.save(audio);

    perform(
      multipart("/api/v1/audio/" + audio.getId())
        .param("title", "Updated Test Audio")
        .param("author", "Updated Test Author")
        .param("album", "Updated Test Album")
        .param("year", "2024")
        .with(request -> { request.setMethod("PUT"); return request; }) // Override method to PUT
      ).andExpectAll(
        status().isOk()
      ).andDo(updateResult -> {
        WebResponse<AudioResponse> updateWebResponse = objectMapper.readValue(updateResult.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
    
        assertNotNull(updateWebResponse);
        assertNotNull(updateWebResponse.getData());
        assertEquals(audio.getId(), updateWebResponse.getData().getId());
        assertEquals("Updated Test Audio", updateWebResponse.getData().getTitle());
        assertEquals("Updated Test Author", updateWebResponse.getData().getAuthor());
        assertEquals("Updated Test Album", updateWebResponse.getData().getAlbum());
        assertEquals((short)2024, updateWebResponse.getData().getYear());
      });
  }

  @Test
  void testUpdateAudioWithUpdatingImageCoverSuccess() throws Exception {
    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(userRepository.findByUsername("test").orElseThrow());
    audio.setTitle("Test Audio");
    audio.setStorageKey("random-string");
    audio.setMimeType("audio/mpeg");
    audio.setFileSize(1024L);
    audio.setCoverVersion(1);
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());
    audioRepository.save(audio);

    MockMultipartFile newImageCover = new MockMultipartFile(
      "imageCover",
      "new-test-cover.jpg",
      "image/jpeg",
      "New test image content".getBytes()
    );

    perform(
      multipart("/api/v1/audio/" + audio.getId())
        .file(newImageCover)
        .param("title", "Updated Test Audio with New Cover")
        .with(request -> { request.setMethod("PUT"); return request; }) // Override method to PUT
      ).andExpectAll(
        status().isOk()
      ).andDo(updateResult -> {
        WebResponse<AudioResponse> updateWebResponse = objectMapper.readValue(updateResult.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
    
        assertNotNull(updateWebResponse);
        assertNotNull(updateWebResponse.getData());
        assertEquals(audio.getId(), updateWebResponse.getData().getId());
        assertEquals("Updated Test Audio with New Cover", updateWebResponse.getData().getTitle());
        assertEquals(2, updateWebResponse.getData().getCoverVersion());
      });
  }

  @Test
  void testUpdateAudioEmptyTitleValidationError() throws Exception {
    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(userRepository.findByUsername("test").orElseThrow());
    audio.setTitle("Test Audio");
    audio.setStorageKey("random-string");
    audio.setMimeType("audio/mpeg");
    audio.setFileSize(1024L);
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());
    audioRepository.save(audio);

    perform(
      multipart("/api/v1/audio/" + audio.getId())
        .param("title", "") // Empty title to trigger validation error
        .with(request -> { request.setMethod("PUT"); return request; }) // Override method to PUT
      ).andExpectAll(
        status().isBadRequest()
      ).andDo(updateResult -> {
        WebResponse<AudioResponse> updateWebResponse = objectMapper.readValue(updateResult.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
    
        assertNotNull(updateWebResponse);
        assertNull(updateWebResponse.getData());
        assertNotNull(updateWebResponse.getErrors());
        assertTrue(updateWebResponse.getErrors().contains("Title is required"));
      });
  }

  @Test
  void testDeleteAudioSuccess() throws Exception {
    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(userRepository.findByUsername("test").orElseThrow());
    audio.setTitle("Test Audio");
    audio.setStorageKey("random-string");
    audio.setMimeType("audio/mpeg");
    audio.setFileSize(1024L);
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());
    audioRepository.save(audio);

    perform(delete("/api/v1/audio/" + audio.getId()))
      .andExpectAll(
        status().isOk()
      ).andDo(deleteResult -> {
        WebResponse<String> deleteWebResponse = objectMapper.readValue(deleteResult.getResponse().getContentAsString(), new TypeReference<WebResponse<String>>() {});
    
        assertNotNull(deleteWebResponse);
        assertNotNull(deleteWebResponse.getData());
        assertEquals("Audio deleted successfully", deleteWebResponse.getData());

        // Verify that the audio is deleted from the repository
        assertFalse(audioRepository.findById(audio.getId()).isPresent());
      });
  }

  @Test
  void testListAudioSuccess() throws Exception {
    
    Audio audio1 = new Audio();
    audio1.setId(UUID.randomUUID());
    audio1.setUser(userRepository.findByUsername("test").orElseThrow());
    audio1.setTitle("Test Audio 1");
    audio1.setStorageKey("random-string");
    audio1.setMimeType("audio/mpeg");
    audio1.setFileSize(1024L);
    audio1.setCreatedAt(LocalDateTime.now());
    audio1.setUpdatedAt(LocalDateTime.now());
    audioRepository.save(audio1);

    Audio audio2 = new Audio();
    audio2.setId(UUID.randomUUID());
    audio2.setUser(userRepository.findByUsername("test").orElseThrow());
    audio2.setTitle("Test Audio 2");
    audio2.setStorageKey("random-string-2");
    audio2.setMimeType("audio/mpeg");
    audio2.setFileSize(1024L);
    audio2.setCreatedAt(LocalDateTime.now());
    audio2.setUpdatedAt(LocalDateTime.now());
    audioRepository.save(audio2);

    // List all audios
    perform(get("/api/v1/audio"))
      .andExpectAll(
        status().isOk()
      ).andDo(result -> {
        WebResponse<List<AudioResponse>> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<List<AudioResponse>>>() {});
    
        assertNotNull(webResponse);
        assertNotNull(webResponse.getData());
        assertEquals(2, webResponse.getData().size());

        AudioResponse audioResponse1 = webResponse.getData().get(0);
        AudioResponse audioResponse2 = webResponse.getData().get(1);

        assertEquals("Test Audio 1", audioResponse1.getTitle());
        assertEquals("Test Audio 2", audioResponse2.getTitle());
      });
  }

  private String obtainAccessToken() throws Exception {
    LoginRequest loginRequest = new LoginRequest();
    loginRequest.setUsername("test");
    loginRequest.setPassword("test");

    String responseJson = mockMvc.perform(post("/api/auth/login")
        .contentType("application/json")
        .content(objectMapper.writeValueAsString(loginRequest))
      ).andExpect(status().isOk())
      .andReturn()
      .getResponse()
      .getContentAsString();

    WebResponse<AuthResponse> response = objectMapper.readValue(responseJson, new TypeReference<WebResponse<AuthResponse>>() {});

    return response.getData().getToken();
  }

  @Test
  void testUpdateLyricsPinsRecord() throws Exception {
    Audio audio = saveAudio("Test Audio", "Test Author", null, false);

    perform(lyricsRequest(audio.getId(), "{\"lrclibId\": 3396226, \"pinned\": true}"))
      .andExpect(status().isOk())
      .andDo(result -> {
        WebResponse<AudioResponse> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<AudioResponse>>() {});
        assertEquals(3396226L, webResponse.getData().getLrclibId());
        assertTrue(webResponse.getData().getLyricsPinned());
      });

    Audio saved = audioRepository.findById(audio.getId()).orElseThrow();
    assertEquals(3396226L, saved.getLrclibId());
    assertTrue(saved.isLyricsPinned());
  }

  @Test
  void testUpdateLyricsMarksAudioAsHavingNoLyrics() throws Exception {
    Audio audio = saveAudio("Test Audio", "Test Author", 42L, false);

    perform(lyricsRequest(audio.getId(), "{\"lrclibId\": null, \"pinned\": true}"))
      .andExpect(status().isOk());

    Audio saved = audioRepository.findById(audio.getId()).orElseThrow();
    assertNull(saved.getLrclibId());
    assertTrue(saved.isLyricsPinned());
  }

  @Test
  void testUpdateLyricsWithoutPinnedFieldStoresAutomaticMatch() throws Exception {
    Audio audio = saveAudio("Test Audio", "Test Author", null, false);

    perform(lyricsRequest(audio.getId(), "{\"lrclibId\": 7}"))
      .andExpect(status().isOk());

    Audio saved = audioRepository.findById(audio.getId()).orElseThrow();
    assertEquals(7L, saved.getLrclibId());
    assertFalse(saved.isLyricsPinned());
  }

  @Test
  void testUpdateLyricsRejectsNonPositiveId() throws Exception {
    Audio audio = saveAudio("Test Audio", "Test Author", null, false);

    perform(lyricsRequest(audio.getId(), "{\"lrclibId\": 0, \"pinned\": true}"))
      .andExpect(status().isBadRequest());

    assertNull(audioRepository.findById(audio.getId()).orElseThrow().getLrclibId());
  }

  @Test
  void testUpdateLyricsNotFound() throws Exception {
    perform(lyricsRequest(UUID.randomUUID(), "{\"lrclibId\": 1, \"pinned\": true}"))
      .andExpect(status().isNotFound());
  }

  @Test
  void testUpdateAudioClearsAutomaticLyricsMatchWhenTitleChanges() throws Exception {
    Audio audio = saveAudio("Test Audio", "Test Author", 42L, false);

    perform(updateRequest(audio.getId(), "Renamed Audio", "Test Author", "New Album"))
      .andExpect(status().isOk());

    assertNull(audioRepository.findById(audio.getId()).orElseThrow().getLrclibId());
  }

  @Test
  void testUpdateAudioKeepsAutomaticLyricsMatchWhenTitleAndArtistStay() throws Exception {
    Audio audio = saveAudio("Test Audio", "Test Author", 42L, false);

    perform(updateRequest(audio.getId(), "Test Audio", "Test Author", "New Album"))
      .andExpect(status().isOk());

    assertEquals(42L, audioRepository.findById(audio.getId()).orElseThrow().getLrclibId());
  }

  @Test
  void testUpdateAudioKeepsPinnedLyrics() throws Exception {
    Audio audio = saveAudio("Test Audio", "Test Author", 42L, true);

    perform(updateRequest(audio.getId(), "Renamed Audio", "Other Author", null))
      .andExpect(status().isOk());

    Audio saved = audioRepository.findById(audio.getId()).orElseThrow();
    assertEquals(42L, saved.getLrclibId());
    assertTrue(saved.isLyricsPinned());
  }

  private Audio saveAudio(String title, String author, Long lrclibId, boolean lyricsPinned) {
    Audio audio = new Audio();
    audio.setId(UUID.randomUUID());
    audio.setUser(userRepository.findByUsername("test").orElseThrow());
    audio.setTitle(title);
    audio.setAuthor(author);
    audio.setStorageKey("random-string");
    audio.setMimeType("audio/mpeg");
    audio.setFileSize(1024L);
    audio.setLrclibId(lrclibId);
    audio.setLyricsPinned(lyricsPinned);
    audio.setCreatedAt(LocalDateTime.now());
    audio.setUpdatedAt(LocalDateTime.now());
    return audioRepository.save(audio);
  }

  private MockHttpServletRequestBuilder lyricsRequest(UUID audioId, String json) {
    return put("/api/v1/audio/" + audioId + "/lyrics")
      .contentType("application/json")
      .content(json);
  }

  private MockMultipartHttpServletRequestBuilder updateRequest(UUID audioId, String title, String author, String album) {
    MockMultipartHttpServletRequestBuilder request = multipart("/api/v1/audio/" + audioId);
    request.param("title", title);
    if (author != null) request.param("author", author);
    if (album != null) request.param("album", album);
    request.with(req -> { req.setMethod("PUT"); return req; });
    return request;
  }

  private ResultActions perform(MockMultipartHttpServletRequestBuilder request) throws Exception {
    return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
  }

  private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
    return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
  }
}
