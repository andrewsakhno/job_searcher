package com.jobsearcher.repository;

import com.jobsearcher.model.JobApplicationEmailMatch;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * CRUD + lookups for {@link JobApplicationEmailMatch}. Naming mirrors the derived-query idioms
 * already used elsewhere (e.g. {@code NoteRepository.findAllByOrderByCreatedAtDesc}).
 */
public interface JobApplicationEmailMatchRepository extends JpaRepository<JobApplicationEmailMatch, Long> {

    /** All matched emails for one vacancy, newest first — backs the per-vacancy "history" modal. */
    List<JobApplicationEmailMatch> findByJobIdOrderByReceivedAtDesc(String jobId);

    /** Service-layer dedup guard: whether this exact (vacancy, Gmail message) pair is already recorded. */
    boolean existsByJobIdAndGmailMessageId(String jobId, String gmailMessageId);

    /** All matches across a set of vacancies — scoped lookup backing {@code latestByJobId}, avoiding a full-table scan. */
    List<JobApplicationEmailMatch> findByJobIdIn(List<String> jobIds);

    /**
     * Rows still awaiting classification. Not strictly required for the manual flow — the durable
     * {@code llm_processing_queue} row (see {@code RateLimiterService.rehydrateOnStartup}) already
     * re-enqueues an in-flight classification across a restart — but kept as a cheap
     * resume-after-restart / diagnostic hook.
     */
    List<JobApplicationEmailMatch> findByClassificationIsNull();
}
