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
 * One-time migration from the old {@code vacancy_skills}/{@code archived_vacancy_skills} design
 * (one text row per (job, skill), the same name repeated across every vacancy that had it) to a
 * normalized many-to-one against {@link com.jobsearcher.model.Skill} (table {@code skills}), so a
 * vacancy no longer duplicates skill text and a vacancy's deletion never touches the vocabulary.
 * Hibernate's {@code ddl-auto=update} only adds the new {@code skill_id} join column — it leaves the
 * legacy {@code skill} text column in place, which is exactly what this runner reads from. Mirrors
 * {@link UserIdBackfillRunner}: idempotent (seed via {@code ON CONFLICT DO NOTHING}, backfill guarded
 * by {@code skill_id IS NULL}), no-op on every startup after the first.
 */
@Component
public class SkillNormalizationBackfillRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SkillNormalizationBackfillRunner.class);

    private final JobPostingRepository jobPostingRepository;
    private final ArchivedJobPostingRepository archivedJobPostingRepository;

    public SkillNormalizationBackfillRunner(JobPostingRepository jobPostingRepository,
                                            ArchivedJobPostingRepository archivedJobPostingRepository) {
        this.jobPostingRepository = jobPostingRepository;
        this.archivedJobPostingRepository = archivedJobPostingRepository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int seeded = jobPostingRepository.seedSkillsVocabularyFromVacancySkills()
                + archivedJobPostingRepository.seedSkillsVocabularyFromArchivedVacancySkills();
        int linked = jobPostingRepository.backfillSkillIdOnVacancySkills()
                + archivedJobPostingRepository.backfillSkillIdOnArchivedVacancySkills();
        if (seeded > 0 || linked > 0) {
            log.info("Skill normalization backfill: seeded {} new skills row(s), linked {} legacy vacancy_skills/archived_vacancy_skills row(s) to skill_id.",
                    seeded, linked);
        }
    }
}
