package com.sonetopia.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

import com.sonetopia.entity.Playlist;
import com.sonetopia.entity.User;
import com.sonetopia.model.AuthResponse;
import com.sonetopia.model.LoginRequest;
import com.sonetopia.model.WebResponse;
import com.sonetopia.model.CreatePlaylistRequest;
import com.sonetopia.model.PlaylistCoverResponse;
import com.sonetopia.model.PlaylistResponse;
import com.sonetopia.repository.PlaylistRepository;
import com.sonetopia.repository.UserRepository;
import com.sonetopia.service.LocalAudioStorageService;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc 
public class PlaylistControllerTest {

  @Autowired 
  private MockMvc mockMvc;

  @Autowired 
  private PlaylistRepository playlistRepository;

  @Autowired 
  private UserRepository userRepository;

  @Autowired 
  private ObjectMapper objectMapper;

  @Autowired
  private PasswordEncoder passwordEncoder;

  @Autowired
  private LocalAudioStorageService localAudioStorageService;

  private String accessToken;

  @BeforeEach 
  void setUp() throws Exception {
    playlistRepository.deleteAll();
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
  void testCreatePlaylistSuccess() throws Exception {
    CreatePlaylistRequest request = new CreatePlaylistRequest();
    request.setTitle("Test Playlist");

    perform(post("/api/v1/playlists")
        .contentType("application/json")
        .content(objectMapper.writeValueAsString(request))
    ).andExpectAll(
        status().isOk()
    ).andDo(result -> {
      WebResponse<PlaylistResponse> response = objectMapper.readValue(
        result.getResponse().getContentAsString(),
        new TypeReference<WebResponse<PlaylistResponse>>() {}
      );

      assertNotNull(response.getData().getId());
      assertEquals("Test Playlist", response.getData().getTitle());
      assertNotNull(response.getData().getCreatedAt());
      assertNotNull(response.getData().getUpdatedAt());
    });
  }

  @Test 
  void testCreatePlaylistValidationError() throws Exception {
    CreatePlaylistRequest request = new CreatePlaylistRequest();
    request.setTitle(""); // Invalid title

    perform(post("/api/v1/playlists")
        .contentType("application/json")
        .content(objectMapper.writeValueAsString(request))
    ).andExpectAll(
        status().isBadRequest()
    ).andDo(result -> {
        WebResponse<PlaylistResponse> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<PlaylistResponse>>() {});
    
        assertNotNull(webResponse);
        assertNull(webResponse.getData());
        assertNotNull(webResponse.getErrors());
        assertTrue(webResponse.getErrors().contains("Title is required"));
    });
  }

  @Test
  void testGetPlaylistSuccess() throws Exception {
    Playlist playlist = new Playlist();
    playlist.setUser(userRepository.findByUsername("test").orElseThrow());
    playlist.setTitle("Test Playlist");
    playlist.setCreatedAt(LocalDateTime.now());
    playlist.setUpdatedAt(LocalDateTime.now());
    playlistRepository.save(playlist);

    perform(get("/api/v1/playlists/" + playlist.getId())
        .contentType("application/json")
    ).andExpectAll(
        status().isOk()
    ).andDo(result -> {
      WebResponse<PlaylistResponse> response = objectMapper.readValue(
        result.getResponse().getContentAsString(),
        new TypeReference<WebResponse<PlaylistResponse>>() {}
      );

      assertNotNull(response.getData());
      assertEquals(playlist.getId(), response.getData().getId());
      assertEquals("Test Playlist", response.getData().getTitle());
      assertNotNull(response.getData().getCreatedAt());
      assertNotNull(response.getData().getUpdatedAt());
    });
  }

  @Test
  void testGetPlaylistNotFound() throws Exception {
    perform(get("/api/v1/playlists/" + UUID.randomUUID())
        .contentType("application/json")
    ).andExpectAll(
        status().isNotFound()
    ).andDo(result -> {
      WebResponse<PlaylistResponse> response = objectMapper.readValue(
        result.getResponse().getContentAsString(),
        new TypeReference<WebResponse<PlaylistResponse>>() {}
      );

      assertNull(response.getData());
      assertNotNull(response.getErrors());
      assertTrue(response.getErrors().contains("Playlist not found"));
    });
  }

  @Test
  void testUpdatePlaylistSuccess() throws Exception {
    Playlist playlist = new Playlist();
    playlist.setUser(userRepository.findByUsername("test").orElseThrow());
    playlist.setTitle("Test Playlist");
    playlist.setCreatedAt(LocalDateTime.now());
    playlist.setUpdatedAt(LocalDateTime.now());
    playlistRepository.save(playlist);

    CreatePlaylistRequest request = new CreatePlaylistRequest();
    request.setTitle("Updated Playlist");

    perform(put("/api/v1/playlists/" + playlist.getId())
        .contentType("application/json")
        .content(objectMapper.writeValueAsString(request))
    ).andExpectAll(
        status().isOk()
    ).andDo(result -> {
      WebResponse<PlaylistResponse> response = objectMapper.readValue(
        result.getResponse().getContentAsString(),
        new TypeReference<WebResponse<PlaylistResponse>>() {}
      );

      assertNotNull(response.getData());
      assertEquals(playlist.getId(), response.getData().getId());
      assertEquals("Updated Playlist", response.getData().getTitle());
      assertNotNull(response.getData().getCreatedAt());
      assertNotNull(response.getData().getUpdatedAt());
    });
  }

  @Test
  void testUpdatePlaylistValidationError() throws Exception {
    Playlist playlist = new Playlist();
    playlist.setUser(userRepository.findByUsername("test").orElseThrow());
    playlist.setTitle("Test Playlist");
    playlist.setCreatedAt(LocalDateTime.now());
    playlist.setUpdatedAt(LocalDateTime.now());
    playlistRepository.save(playlist);

    CreatePlaylistRequest request = new CreatePlaylistRequest();
    request.setTitle(""); // Invalid title

    perform(put("/api/v1/playlists/" + playlist.getId())
        .contentType("application/json")
        .content(objectMapper.writeValueAsString(request))
    ).andExpectAll(
        status().isBadRequest()
    ).andDo(result -> {
        WebResponse<PlaylistResponse> webResponse = objectMapper.readValue(result.getResponse().getContentAsString(), new TypeReference<WebResponse<PlaylistResponse>>() {});
    
        assertNotNull(webResponse);
        assertNull(webResponse.getData());
        assertNotNull(webResponse.getErrors());
        assertTrue(webResponse.getErrors().contains("Title is required"));
    });
  }

  @Test
  void testDeletePlaylistSuccess() throws Exception {
    Playlist playlist = new Playlist();
    playlist.setUser(userRepository.findByUsername("test").orElseThrow());
    playlist.setTitle("Test Playlist");
    playlist.setCreatedAt(LocalDateTime.now());
    playlist.setUpdatedAt(LocalDateTime.now());
    playlistRepository.save(playlist);

    perform(delete("/api/v1/playlists/" + playlist.getId())
        .contentType("application/json")
    ).andExpectAll(
        status().isOk()
    ).andDo(result -> {
      WebResponse<UUID> response = objectMapper.readValue(
        result.getResponse().getContentAsString(),
        new TypeReference<WebResponse<UUID>>() {}
      );

      assertNotNull(response.getData());
      assertEquals(playlist.getId(), response.getData());
    });
  }

  @Test
  void testListPlaylistsSuccess() throws Exception {
    Playlist playlist1 = new Playlist();
    playlist1.setUser(userRepository.findByUsername("test").orElseThrow());
    playlist1.setTitle("Playlist 1");
    playlist1.setCreatedAt(LocalDateTime.now());
    playlist1.setUpdatedAt(LocalDateTime.now());
    playlistRepository.save(playlist1);

    Playlist playlist2 = new Playlist();
    playlist2.setUser(userRepository.findByUsername("test").orElseThrow());
    playlist2.setTitle("Playlist 2");
    playlist2.setCreatedAt(LocalDateTime.now());
    playlist2.setUpdatedAt(LocalDateTime.now());
    playlistRepository.save(playlist2);

    perform(get("/api/v1/playlists")
        .contentType("application/json")
    ).andExpectAll(
        status().isOk()
    ).andDo(result -> {
      WebResponse<List<PlaylistResponse>> response = objectMapper.readValue(
        result.getResponse().getContentAsString(),
        new TypeReference<WebResponse<List<PlaylistResponse>>>() {}
      );

      assertNotNull(response.getData());
      assertEquals(2, response.getData().size());
      assertTrue(response.getData().stream().anyMatch(p -> p.getId().equals(playlist1.getId())));
      assertTrue(response.getData().stream().anyMatch(p -> p.getId().equals(playlist2.getId())));
    });
  }

  @Test
  void testSetPlaylistCoverStoresFileAndServesIt() throws Exception {
    Playlist playlist = savePlaylist();

    PlaylistResponse response = uploadCover(playlist, "cover.jpg", "image/jpeg", "first cover");
    assertEquals(1, response.getCoverVersion());

    Playlist saved = playlistRepository.findById(playlist.getId()).orElseThrow();
    assertTrue(Files.exists(localAudioStorageService.resolveStorageKey(saved.getCoverStorageKey())));
    assertEquals(11L, storageUsed());

    String signedUrl = data(
      perform(get("/api/v1/playlists/" + playlist.getId() + "/cover")).andExpect(status().isOk()),
      new TypeReference<WebResponse<PlaylistCoverResponse>>() {}
    ).getSignedUrl();

    // no Authorization header: the signature is what grants access
    mockMvc.perform(get(signedUrl)).andExpectAll(
      status().isOk(),
      content().contentType("image/jpeg"),
      content().bytes("first cover".getBytes())
    );
    mockMvc.perform(get(signedUrl + "x")).andExpect(status().isUnauthorized());
  }

  @Test
  void testReplacePlaylistCoverRemovesOldFileAndAdjustsUsage() throws Exception {
    Playlist playlist = savePlaylist();
    uploadCover(playlist, "cover.jpg", "image/jpeg", "first cover");
    Path first = coverPath(playlist);

    PlaylistResponse response = uploadCover(playlist, "cover.png", "image/png", "new");

    assertEquals(2, response.getCoverVersion());
    assertFalse(Files.exists(first));
    assertTrue(Files.exists(coverPath(playlist)));
    assertEquals(3L, storageUsed());
  }

  @Test
  void testRemovePlaylistCoverFreesStorageAndKeepsCountingVersions() throws Exception {
    Playlist playlist = savePlaylist();
    uploadCover(playlist, "cover.jpg", "image/jpeg", "first cover");
    Path path = coverPath(playlist);

    PlaylistResponse removed = data(
      perform(delete("/api/v1/playlists/" + playlist.getId() + "/cover")).andExpect(status().isOk()),
      new TypeReference<WebResponse<PlaylistResponse>>() {}
    );

    assertNull(removed.getCoverVersion());
    assertFalse(Files.exists(path));
    assertEquals(0L, storageUsed());
    perform(get("/api/v1/playlists/" + playlist.getId() + "/cover")).andExpect(status().isNotFound());

    // a client that still caches version 1 must not mistake the next cover for it
    assertEquals(2, uploadCover(playlist, "cover.jpg", "image/jpeg", "again").getCoverVersion());
  }

  @Test
  void testDeletePlaylistRemovesCover() throws Exception {
    Playlist playlist = savePlaylist();
    uploadCover(playlist, "cover.jpg", "image/jpeg", "first cover");
    Path path = coverPath(playlist);

    perform(delete("/api/v1/playlists/" + playlist.getId())).andExpect(status().isOk());

    assertFalse(Files.exists(path));
    assertEquals(0L, storageUsed());
  }

  @Test
  void testSetPlaylistCoverRejectsMissingOrUnsupportedFile() throws Exception {
    Playlist playlist = savePlaylist();
    String url = "/api/v1/playlists/" + playlist.getId() + "/cover";

    perform(multipart(HttpMethod.PUT, url)).andExpect(status().isBadRequest());
    perform(multipart(HttpMethod.PUT, url)
      .file(new MockMultipartFile("imageCover", "cover.gif", "image/gif", "gif".getBytes()))
    ).andExpect(status().isBadRequest());

    assertEquals(0L, storageUsed());
  }

  @Test
  void testPlaylistCoverOfAnotherUserIsNotFound() throws Exception {
    User other = new User();
    other.setUsername("other");
    other.setName("Other User");
    other.setEmail("other@gmail.com");
    other.setPassword(passwordEncoder.encode("other"));
    other.setStorageUsed(0L);
    other.setIsAdmin(false);
    other.setEmailVerifiedAt(LocalDateTime.now());
    other.setCreatedAt(LocalDateTime.now());
    other.setUpdatedAt(LocalDateTime.now());
    userRepository.save(other);

    Playlist playlist = savePlaylist(other);
    String url = "/api/v1/playlists/" + playlist.getId() + "/cover";

    perform(multipart(HttpMethod.PUT, url)
      .file(new MockMultipartFile("imageCover", "cover.jpg", "image/jpeg", "cover".getBytes()))
    ).andExpect(status().isNotFound());
    perform(get(url)).andExpect(status().isNotFound());
    perform(delete(url)).andExpect(status().isNotFound());
  }

  private Playlist savePlaylist() {
    return savePlaylist(userRepository.findByUsername("test").orElseThrow());
  }

  private Playlist savePlaylist(User owner) {
    Playlist playlist = new Playlist();
    playlist.setUser(owner);
    playlist.setTitle("Test Playlist");
    playlist.setCreatedAt(LocalDateTime.now());
    playlist.setUpdatedAt(LocalDateTime.now());
    return playlistRepository.save(playlist);
  }

  private PlaylistResponse uploadCover(Playlist playlist, String name, String type, String content) throws Exception {
    return data(
      perform(multipart(HttpMethod.PUT, "/api/v1/playlists/" + playlist.getId() + "/cover")
        .file(new MockMultipartFile("imageCover", name, type, content.getBytes()))
      ).andExpect(status().isOk()),
      new TypeReference<WebResponse<PlaylistResponse>>() {}
    );
  }

  private Path coverPath(Playlist playlist) {
    String key = playlistRepository.findById(playlist.getId()).orElseThrow().getCoverStorageKey();
    return localAudioStorageService.resolveStorageKey(key);
  }

  private long storageUsed() {
    return userRepository.findByUsername("test").orElseThrow().getStorageUsed();
  }

  private <T> T data(ResultActions result, TypeReference<WebResponse<T>> type) throws Exception {
    return objectMapper.readValue(result.andReturn().getResponse().getContentAsString(), type).getData();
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

  private ResultActions perform(MockMultipartHttpServletRequestBuilder request) throws Exception {
    return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
  }

  private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
    return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
  }
}
