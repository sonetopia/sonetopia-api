package com.sonetopia.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import com.sonetopia.entity.Audio;
import com.sonetopia.entity.User;
import com.sonetopia.model.LibrarySong;

public interface AudioRepository extends JpaRepository<Audio, UUID>, JpaSpecificationExecutor<Audio> {

  Optional<Audio> findByIdAndUser(UUID id, User user);
  
  List<Audio> findByUser(User user);

  List<Audio> findByUserAndSourceUrlIn(User user, Collection<String> sourceUrls);

  @Query("""
    SELECT new com.sonetopia.model.LibrarySong(audio.id, audio.title, audio.author, audio.duration, audio.sourceUrl)
    FROM Audio audio WHERE audio.user = :user ORDER BY audio.createdAt""")
  List<LibrarySong> findLibrarySongs(User user);

  List<Audio> findBySourceUrlIsNull();

  List<Audio> findByStorageKeyEndingWithOrderByCreatedAtAsc(String suffix);

  /** Changes nothing else, so it cannot undo what the user edits meanwhile. */
  @Transactional
  @Modifying
  @Query("UPDATE Audio audio SET audio.duration = :duration WHERE audio.id = :id")
  int updateDuration(UUID id, int duration);

  List<Audio> findBySourceUrlStartingWithAndMimeTypeNotOrderByCreatedAtAsc(String prefix, String mimeType);
}
