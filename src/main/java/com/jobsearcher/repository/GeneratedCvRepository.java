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

    /** jobIds whose last attempt asked the candidate to clarify (status=NEEDS_INPUT) — for the webapp table's clarification-pending icon. */
    @Query("select g.jobId from GeneratedCv g where g.status = 'NEEDS_INPUT'")
    List<String> findNeedsInputJobIds();

    /** jobIds of usable CVs (status OK/NULL) whose rendered PDF failed the ATS-readability check. */
    @Query("select g.jobId from GeneratedCv g where g.atsWarning is not null and (g.status is null or g.status = 'OK')")
    List<String> findAtsWarningJobIds();

    /** One-time backfill for rows created before {@code user_id} existed. See {@code UserIdBackfillRunner}. */
    @Modifying
    @Transactional
    @Query("UPDATE GeneratedCv g SET g.userId = :userId WHERE g.userId IS NULL")
    int backfillMissingUserId(@Param("userId") String userId);
}
