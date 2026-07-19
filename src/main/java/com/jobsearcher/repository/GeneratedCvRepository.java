package com.jobsearcher.repository;

import com.jobsearcher.model.GeneratedCv;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface GeneratedCvRepository extends JpaRepository<GeneratedCv, Long> {

    Optional<GeneratedCv> findByJobId(String jobId);

    void deleteByJobId(String jobId);

    /** jobIds with a usable generated CV; NULL status predates the ERROR state and counts as OK. */
    @Query("select g.jobId from GeneratedCv g where g.status is null or g.status = 'OK'")
    List<String> findAllJobIds();

    @Query("select g.jobId from GeneratedCv g where g.status = 'ERROR'")
    List<String> findErrorJobIds();

    /** One-time backfill for rows created before {@code user_id} existed. See {@code UserIdBackfillRunner}. */
    @Modifying
    @Transactional
    @Query("UPDATE GeneratedCv g SET g.userId = :userId WHERE g.userId IS NULL")
    int backfillMissingUserId(@Param("userId") String userId);
}
