package com.sonetopia.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.sonetopia.entity.PlaylistImport;
import com.sonetopia.entity.User;

public interface PlaylistImportRepository extends JpaRepository<PlaylistImport, UUID> {

  Optional<PlaylistImport> findByIdAndUser(UUID id, User user);

  List<PlaylistImport> findByUserOrderByCreatedAtDesc(User user);

  boolean existsByUserAndFinishedAtIsNull(User user);
}
