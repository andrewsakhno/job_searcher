package com.jobsearcher.repository;

import com.jobsearcher.model.ArchivedJobPosting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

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

    /** {@code JobPostingRepository#seedSkillsVocabularyFromVacancySkills()}, for {@code archived_vacancy_skills}. See {@code SkillNormalizationBackfillRunner}. */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO skills (name)
            SELECT DISTINCT skill FROM archived_vacancy_skills WHERE skill IS NOT NULL
            ON CONFLICT (name) DO NOTHING
            """, nativeQuery = true)
    int seedSkillsVocabularyFromArchivedVacancySkills();

    /** {@code JobPostingRepository#backfillSkillIdOnVacancySkills()}, for {@code archived_vacancy_skills}. */
    @Modifying
    @Transactional
    @Query(value = """
            UPDATE archived_vacancy_skills avs
            SET skill_id = sk.id
            FROM skills sk
            WHERE sk.name = avs.skill AND avs.skill_id IS NULL
            """, nativeQuery = true)
    int backfillSkillIdOnArchivedVacancySkills();

    /** Purge step 1/4: drop {@code archived_vacancy_locations} rows for vacancies older than {@code cutoff} (FK has no ON DELETE CASCADE). */
    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM archived_vacancy_locations WHERE job_id IN (
                SELECT id FROM archived_vacancies WHERE discovered_at < :cutoff
            )
            """, nativeQuery = true)
    void deletePurgeableLocations(@Param("cutoff") LocalDateTime cutoff);

    /** Purge step 2/4: drop {@code archived_vacancy_skills} rows for vacancies older than {@code cutoff}. */
    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM archived_vacancy_skills WHERE job_id IN (
                SELECT id FROM archived_vacancies WHERE discovered_at < :cutoff
            )
            """, nativeQuery = true)
    void deletePurgeableSkills(@Param("cutoff") LocalDateTime cutoff);

    /** Purge step 3/4: drop {@code archived_vacancy_roles} rows for vacancies older than {@code cutoff}. */
    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM archived_vacancy_roles WHERE job_id IN (
                SELECT id FROM archived_vacancies WHERE discovered_at < :cutoff
            )
            """, nativeQuery = true)
    void deletePurgeableRoles(@Param("cutoff") LocalDateTime cutoff);

    /** Purge step 4/4: drop the {@code archived_vacancies} rows themselves (children already gone). Returns rows deleted. */
    @Modifying
    @Transactional
    @Query(value = "DELETE FROM archived_vacancies WHERE discovered_at < :cutoff", nativeQuery = true)
    int deletePurgeableVacancies(@Param("cutoff") LocalDateTime cutoff);

    /** {@code JobPostingRepository#dedupeRoleCasingPerJob()}, for {@code archived_vacancy_roles}. */
    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM archived_vacancy_roles WHERE ctid IN (
                SELECT ctid FROM (
                    SELECT ctid, ROW_NUMBER() OVER (PARTITION BY job_id, LOWER(TRIM(role)) ORDER BY role) AS rn
                    FROM archived_vacancy_roles
                ) ranked WHERE rn > 1
            )
            """, nativeQuery = true)
    int dedupeRoleCasingPerJob();

    /** {@code JobPostingRepository#canonicalizeRoleCasing()}, for {@code archived_vacancy_roles}. */
    @Modifying
    @Transactional
    @Query(value = """
            WITH counts AS (
                SELECT role, COUNT(*) AS cnt, LOWER(TRIM(role)) AS norm
                FROM archived_vacancy_roles GROUP BY role
            ),
            canonical AS (
                SELECT DISTINCT ON (norm) norm, role AS canon
                FROM counts
                ORDER BY norm, cnt DESC, role ASC
            )
            UPDATE archived_vacancy_roles avr
            SET role = c.canon
            FROM canonical c
            WHERE LOWER(TRIM(avr.role)) = c.norm AND avr.role <> c.canon
            """, nativeQuery = true)
    int canonicalizeRoleCasing();
}
