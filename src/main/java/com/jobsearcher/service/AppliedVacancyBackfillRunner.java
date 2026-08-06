package com.jobsearcher.service;

import com.jobsearcher.repository.AppliedVacancyRepository;
import com.jobsearcher.repository.JobPostingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * One-time backfill for the {@code job_posting_applied} table's move from a JPA
 * {@code @SecondaryTable} of {@code JobPosting} to an independent snapshot entity ({@link
 * com.jobsearcher.model.AppliedVacancy}): copies pre-existing {@code applied_at} values onto the
 * new {@code job_postings.applied_at} column, then fills the new snapshot columns
 * (title/company/skills/description) on any {@code job_posting_applied} row that predates them.
 * Mirrors {@link UserIdBackfillRunner}: idempotent, no-op on every startup after the first. Runs
 * after Hibernate's {@code ddl-auto=update} has already added the new columns.
 */
@Component
public class AppliedVacancyBackfillRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AppliedVacancyBackfillRunner.class);

    private final JobPostingRepository jobPostingRepository;
    private final AppliedVacancyRepository appliedVacancyRepository;

    public AppliedVacancyBackfillRunner(JobPostingRepository jobPostingRepository,
                                         AppliedVacancyRepository appliedVacancyRepository) {
        this.jobPostingRepository = jobPostingRepository;
        this.appliedVacancyRepository = appliedVacancyRepository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int appliedAtBackfilled = jobPostingRepository.backfillAppliedAtFromLegacyApplied();
        int snapshotBackfilled = appliedVacancyRepository.backfillSnapshotFromJobPostings();
        if (appliedAtBackfilled > 0 || snapshotBackfilled > 0) {
            log.info("Backfilled applied_at for {} job_postings row(s) and snapshot columns for {} job_posting_applied row(s).",
                    appliedAtBackfilled, snapshotBackfilled);
        }
    }
}
