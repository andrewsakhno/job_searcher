package com.jobsearcher.repository;

import com.jobsearcher.model.Note;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface NoteRepository extends JpaRepository<Note, Long> {
    List<Note> findAllByOrderByCreatedAtDesc();
    Optional<Note> findByAndroidId(String androidId);

    /** One-time backfill for rows created before {@code user_id} existed. See {@code UserIdBackfillRunner}. */
    @Modifying
    @Transactional
    @Query("UPDATE Note n SET n.userId = :userId WHERE n.userId IS NULL")
    int backfillMissingUserId(@Param("userId") String userId);
}
