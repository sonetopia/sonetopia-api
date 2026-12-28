package com.sonetopia.entity;

import java.time.LocalDateTime;
import java.util.UUID;

import org.hibernate.annotations.UuidGenerator;

import com.sonetopia.model.PlaylistSource;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Setter
@Getter
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "playlist_imports")
public class PlaylistImport {

  @Id
  @UuidGenerator
  private UUID id;

  @ManyToOne
  @JoinColumn(name = "user_id", referencedColumnName = "id")
  private User user;

  @ManyToOne
  @JoinColumn(name = "playlist_id", referencedColumnName = "id")
  private Playlist playlist;

  @Enumerated(EnumType.STRING)
  private PlaylistSource source;

  @Column(name = "with_thumbnail", nullable = false)
  private boolean withThumbnail;

  @Column(name = "created_at")
  private LocalDateTime createdAt;

  @Column(name = "worked_at")
  private LocalDateTime workedAt;

  @Column(name = "finished_at")
  private LocalDateTime finishedAt;
}
