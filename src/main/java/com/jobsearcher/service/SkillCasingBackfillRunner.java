package com.jobsearcher.service;

import com.jobsearcher.repository.ArchivedJobPostingRepository;
import com.jobsearcher.repository.JobPostingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * One-time cleanup for role case-and-whitespace variants ("Java"/"java"/"JAVA ") that accumulated
 * in {@code vacancy_roles} (and its archived mirror) because each scraper writes a role exactly as
 * its source site spells it. Skills no longer need this: since the many-to-one {@code skills}
 * vocabulary table (see {@link com.jobsearcher.model.Skill}), casing is deduped structurally by
 * {@link SkillCanonicalizationService#resolveSkills} at write time, not by a periodic text rewrite.
 * Mirrors {@link UserIdBackfillRunner}: idempotent, no-op on every startup after the first — once
 * every row already matches its canonical spelling, both the dedupe and rewrite queries touch zero
 * rows.
 */
@Component
public class SkillCasingBackfillRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SkillCasingBackfillRunner.class);

    private final JobPostingRepository jobPostingRepository;
    private final ArchivedJobPostingRepository archivedJobPostingRepository;

    public SkillCasingBackfillRunner(JobPostingRepository jobPostingRepository,
                                     ArchivedJobPostingRepository archivedJobPostingRepository) {
        this.jobPostingRepository = jobPostingRepository;
        this.archivedJobPostingRepository = archivedJobPostingRepository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // vacancy_skills/archived_vacancy_skills are left untouched here: they now double as the
        // standing skill vocabulary and must not be deduped/rewritten by an automatic backfill.
        int deduped = jobPostingRepository.dedupeRoleCasingPerJob()
                + archivedJobPostingRepository.dedupeRoleCasingPerJob();
        int rewritten = jobPostingRepository.canonicalizeRoleCasing()
                + archivedJobPostingRepository.canonicalizeRoleCasing();
        if (deduped > 0 || rewritten > 0) {
            log.info("Role casing backfill: removed {} same-job case-duplicate row(s), rewrote {} row(s) to canonical casing.",
                    deduped, rewritten);
        }
    }
}
