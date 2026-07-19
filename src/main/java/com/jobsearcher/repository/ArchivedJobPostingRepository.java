package com.jobsearcher.repository;

import com.jobsearcher.model.ArchivedJobPosting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ArchivedJobPostingRepository extends JpaRepository<ArchivedJobPosting, Long> {

    Optional<ArchivedJobPosting> findByJobId(String jobId);

    @Query("SELECT a.jobId FROM ArchivedJobPosting a WHERE a.jobId IN :ids")
    List<String> findExistingIds(@Param("ids") List<String> ids);

    @Query("SELECT a.jobId FROM ArchivedJobPosting a WHERE a.archivedAt > :since")
    List<String> findJobIdsArchivedSince(@Param("since") LocalDateTime since);

    /**
     * Stamps {@code archivedAt = now()} on rows archived before that column existed, so
     * {@link #findJobIdsArchivedSince} can report them on the next sync — otherwise they stay
     * NULL forever and Android never learns they were compacted. No-op once every row has a value.
     */
    @Modifying
    @Query("UPDATE ArchivedJobPosting a SET a.archivedAt = CURRENT_TIMESTAMP WHERE a.archivedAt IS NULL")
    int backfillMissingArchivedAt();

    /** One-time backfill for rows created before {@code user_id} existed. See {@code UserIdBackfillRunner}. */
    @Modifying
    @Query("UPDATE ArchivedJobPosting a SET a.userId = :userId WHERE a.userId IS NULL")
    int backfillMissingUserId(@Param("userId") String userId);
}
