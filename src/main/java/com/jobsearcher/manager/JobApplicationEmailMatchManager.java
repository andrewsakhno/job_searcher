package com.jobsearcher.manager;

import com.jobsearcher.model.JobApplicationEmailMatch;
import com.jobsearcher.repository.JobApplicationEmailMatchRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Thin {@code @Transactional} wrapper around {@link JobApplicationEmailMatchRepository}, matching the
 * manager/repository convention used across this codebase (e.g. {@code GeneratedCvManager}).
 */
@Component
public class JobApplicationEmailMatchManager {

    private final JobApplicationEmailMatchRepository repository;

    public JobApplicationEmailMatchManager(JobApplicationEmailMatchRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<JobApplicationEmailMatch> findById(Long id) {
        return repository.findById(id);
    }

    /** Every match row — full current state for the Android sync (match volume is small). */
    @Transactional(readOnly = true)
    public List<JobApplicationEmailMatch> findAll() {
        return repository.findAll();
    }

    /** All matched emails for one vacancy, newest first — for the history modal. */
    @Transactional(readOnly = true)
    public List<JobApplicationEmailMatch> findByJobId(String jobId) {
        return repository.findByJobIdOrderByReceivedAtDesc(jobId);
    }

    /** Dedup guard used by the check-and-enqueue flow before inserting a new match. */
    @Transactional(readOnly = true)
    public boolean exists(String jobId, String gmailMessageId) {
        return repository.existsByJobIdAndGmailMessageId(jobId, gmailMessageId);
    }

    @Transactional
    public JobApplicationEmailMatch save(JobApplicationEmailMatch match) {
        return repository.save(match);
    }

    /**
     * Newest match per jobId across the given vacancies, for the applications-page badge. Computed in
     * one scoped query ({@code findByJobIdIn}) rather than per-vacancy round-trips or a full-table scan —
     * the applied-vacancy set is small and matches are few. Absent from the map = no matched email yet
     * for that vacancy.
     */
    @Transactional(readOnly = true)
    public Map<String, JobApplicationEmailMatch> latestByJobId(List<String> jobIds) {
        if (jobIds == null || jobIds.isEmpty()) return Map.of();
        return repository.findByJobIdIn(jobIds).stream()
                .filter(m -> m.getReceivedAt() != null)
                .collect(Collectors.toMap(
                        JobApplicationEmailMatch::getJobId,
                        Function.identity(),
                        (a, b) -> a.getReceivedAt().isAfter(b.getReceivedAt()) ? a : b));
    }

    /** Writes the classification outcome onto a pending row (no-op if the row is gone). */
    @Transactional
    public void applyClassification(Long id, String classification, String reason) {
        repository.findById(id).ifPresent(m -> {
            m.setClassification(classification);
            m.setClassificationReason(reason);
            m.setClassifiedAt(LocalDateTime.now());
            repository.save(m);
        });
    }
}
