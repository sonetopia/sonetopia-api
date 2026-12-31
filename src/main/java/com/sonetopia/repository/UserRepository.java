package com.sonetopia.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import com.sonetopia.entity.User;

public interface UserRepository extends JpaRepository<User, UUID>, JpaSpecificationExecutor<User> {

  Optional<User> findByUsername(String username);

  Optional<User> findByEmail(String email);

  Optional<User> findByEmailIgnoreCase(String email);

  Optional<User> findByGoogleId(String googleId);

  Optional<User> findByGithubId(String githubId);

  Optional<User> findByAppleId(String appleId);

  List<User> findByEmailVerifiedAtIsNullAndCreatedAtBefore(LocalDateTime cutoff);

  long countByEmailVerifiedAtIsNotNull();

  long countByEmailVerifiedAtIsNullAndEmailVerificationSentAtAfter(LocalDateTime cutoff);

  long countByEmailVerifiedAtIsNullAndEmailVerificationSentAtIsNull();

  /** The waiting list, longest wait first. */
  List<User> findByEmailVerifiedAtIsNullAndEmailVerificationSentAtIsNullOrderByCreatedAtAsc();

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u from User u where u.id = :id")
  Optional<User> findByIdForUpdate(UUID id);
}
