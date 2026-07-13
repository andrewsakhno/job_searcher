package com.jobsearcher.service;

import com.jobsearcher.repository.ArchivedJobPostingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * One-time backfill for {@code archived_vacancies} rows compacted before the {@code archived_at}
 * column existed. Without this, those rows stay {@code archivedAt = NULL} forever, so
 * {@link ArchivedJobPostingRepository#findJobIdsArchivedSince} (used by Android sync to know
 * which vacancies to delete locally) never reports them — every vacancy archived before this
 * migration shipped would otherwise stay stuck on Android permanently. Idempotent: only rows
 * still NULL are touched, so this is a no-op on every startup after the first.
 */
@Component
public class ArchivedVacancyBackfillRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ArchivedVacancyBackfillRunner.class);

    private final ArchivedJobPostingRepository repository;

    public ArchivedVacancyBackfillRunner(ArchivedJobPostingRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int updated = repository.backfillMissingArchivedAt();
        if (updated > 0) {
            log.info("Backfilled archived_at for {} pre-existing archived vacancies", updated);
        }
    }
}
