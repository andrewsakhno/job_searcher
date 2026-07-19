package com.jobsearcher.service;

import com.jobsearcher.model.DefaultUser;
import com.jobsearcher.repository.ArchivedJobPostingRepository;
import com.jobsearcher.repository.GeneratedCvRepository;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.repository.NoteRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * One-time backfill for {@code user_id} on the surrogate-PK sync tables (job_postings, notes,
 * archived_vacancies, generated_cvs), stamping {@link DefaultUser#ID} on rows created before that
 * column existed. Mirrors {@link ArchivedVacancyBackfillRunner}: idempotent, no-op on every
 * startup after the first. Filter tables and js_properties (CV-match thresholds) are excluded —
 * their natural value/key primary key would need a composite-PK migration, deferred alongside the
 * multi-user smart-filters redesign.
 */
@Component
public class UserIdBackfillRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(UserIdBackfillRunner.class);

    private final JobPostingRepository jobPostingRepository;
    private final NoteRepository noteRepository;
    private final ArchivedJobPostingRepository archivedJobPostingRepository;
    private final GeneratedCvRepository generatedCvRepository;

    public UserIdBackfillRunner(JobPostingRepository jobPostingRepository,
                                 NoteRepository noteRepository,
                                 ArchivedJobPostingRepository archivedJobPostingRepository,
                                 GeneratedCvRepository generatedCvRepository) {
        this.jobPostingRepository = jobPostingRepository;
        this.noteRepository = noteRepository;
        this.archivedJobPostingRepository = archivedJobPostingRepository;
        this.generatedCvRepository = generatedCvRepository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int updated = jobPostingRepository.backfillMissingUserId(DefaultUser.ID)
            + noteRepository.backfillMissingUserId(DefaultUser.ID)
            + archivedJobPostingRepository.backfillMissingUserId(DefaultUser.ID)
            + generatedCvRepository.backfillMissingUserId(DefaultUser.ID);
        if (updated > 0) {
            log.info("Backfilled user_id for {} pre-existing rows across job_postings/notes/archived_vacancies/generated_cvs", updated);
        }
    }
}
