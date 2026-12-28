package com.sonetopia.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import com.sonetopia.entity.PlaylistImportItem;
import com.sonetopia.entity.PlaylistImportItem.Status;

public interface PlaylistImportItemRepository extends JpaRepository<PlaylistImportItem, Long> {

  List<PlaylistImportItem> findByPlaylistImport_IdInOrderByPositionAsc(Collection<UUID> importIds);

  boolean existsByPlaylistImport_IdAndStatusIn(UUID importId, Collection<Status> statuses);

  /** Imports take turns, so that a long playlist of one user does not hold up everyone else. */
  @Query("""
    SELECT item FROM PlaylistImportItem item JOIN FETCH item.playlistImport job
      JOIN FETCH job.user JOIN FETCH job.playlist
    WHERE item.status = QUEUED AND job.finishedAt IS NULL
    ORDER BY job.workedAt ASC NULLS FIRST, job.createdAt ASC, item.position ASC
    """)
  List<PlaylistImportItem> findNext(Limit limit);

  // Changed by query: the import may have been cancelled while its song was downloading.
  @Transactional
  @Modifying
  @Query("UPDATE PlaylistImportItem item SET item.status = :status, item.error = :error WHERE item.id = :id")
  int updateStatus(Long id, Status status, String error);

  @Transactional
  @Modifying
  @Query("UPDATE PlaylistImportItem item SET item.sourceUrl = :url WHERE item.id = :id")
  int updateSourceUrl(Long id, String url);

  @Transactional
  @Modifying
  @Query("""
    UPDATE PlaylistImportItem item SET item.status = :to, item.error = :error
    WHERE item.playlistImport.id = :importId AND item.status = :from
    """)
  int updateStatuses(UUID importId, Status from, Status to, String error);

  @Transactional
  @Modifying
  @Query("UPDATE PlaylistImportItem item SET item.status = QUEUED WHERE item.status = RUNNING")
  int requeueInterrupted();
}
