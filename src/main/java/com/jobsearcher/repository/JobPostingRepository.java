package com.jobsearcher.repository;

import com.jobsearcher.model.JobPosting;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface JobPostingRepository extends JpaRepository<JobPosting, Long>, JpaSpecificationExecutor<JobPosting> {

    Optional<JobPosting> findByJobId(String jobId);

    boolean existsByMarkedTrue();

    Page<JobPosting> findByTitleContainingIgnoreCase(String title, Pageable pageable);

    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO vacancy_skills (job_id, skill)
            SELECT jp.id, TRIM(s)
            FROM job_postings jp,
                 unnest(string_to_array(:csv, ',')) AS s
            WHERE jp.job_id = :jobId
              AND NOT EXISTS (SELECT 1 FROM vacancy_skills WHERE job_id = jp.id)
              AND TRIM(s) <> ''
            """, nativeQuery = true)
    void updateSkillsIfMissing(@Param("jobId") String jobId, @Param("csv") String csv);

    @Query(value = """
            SELECT job_id FROM job_postings
            WHERE LOWER(title) = LOWER(:title)
              AND LOWER(company) = LOWER(:company)
              AND job_id <> :jobId
              AND duplicate_of IS NULL
            ORDER BY discovered_at ASC
            LIMIT 1
            """, nativeQuery = true)
    Optional<String> findPrimaryId(@Param("title") String title,
                                   @Param("company") String company,
                                   @Param("jobId") String jobId);

    @Query("SELECT j.jobId FROM JobPosting j WHERE j.jobId IN :ids")
    List<String> findExistingIds(@Param("ids") List<String> ids);

    @Query("SELECT j.jobId FROM JobPosting j")
    List<String> findAllJobIds();

    /** Every vacancy the user has applied to ({@code appliedAt} set), newest application first — backs the `/applications` page. */
    List<JobPosting> findByAppliedAtIsNotNullOrderByAppliedAtDesc();

    @Query("""
            SELECT DISTINCT j.company FROM JobPosting j
            WHERE (:keyword = '' OR LOWER(j.title) LIKE CONCAT('%', LOWER(:keyword), '%'))
              AND j.company IS NOT NULL AND j.company <> ''
            """)
    List<String> findDistinctCompanies(@Param("keyword") String keyword);

    @Query("""
            SELECT DISTINCT j.source FROM JobPosting j
            WHERE (:keyword = '' OR LOWER(j.title) LIKE CONCAT('%', LOWER(:keyword), '%'))
              AND j.source IS NOT NULL AND j.source <> ''
            """)
    List<String> findDistinctSources(@Param("keyword") String keyword);

    @Query(value = """
            SELECT DISTINCT vl.location FROM vacancy_locations vl
            JOIN job_postings jp ON jp.id = vl.job_id
            WHERE (:keyword = '' OR jp.title ILIKE '%' || :keyword || '%')
              AND vl.location IS NOT NULL AND vl.location <> ''
            """, nativeQuery = true)
    List<String> findDistinctLocations(@Param("keyword") String keyword);

    @Query("""
            SELECT DISTINCT s FROM JobPosting j
            JOIN j.skillList s
            WHERE (:keyword = '' OR LOWER(j.title) LIKE CONCAT('%', LOWER(:keyword), '%'))
              AND s IS NOT NULL AND s <> ''
            """)
    List<String> findDistinctSkills(@Param("keyword") String keyword);

    @Query("""
            SELECT s AS skill, j.title AS title, j.description AS description FROM JobPosting j
            JOIN j.skillList s
            WHERE (j.dismissed IS NULL OR j.dismissed = false)
              AND s IS NOT NULL AND s <> ''
            ORDER BY j.discoveredAt DESC
            """)
    List<SkillOccurrenceRow> findActiveSkillOccurrences();

    /**
     * One (skill, title, description) row from {@link #findActiveSkillOccurrences()} — carries the
     * posting's own title/description inline so the skill-gap table can show which posting demanded a
     * skill without a second lookup (and without needing to worry about that posting being archived by
     * the time it's shown — no jobId is retained to look up later).
     */
    interface SkillOccurrenceRow {
        String getSkill();
        String getTitle();
        String getDescription();
    }

    /**
     * Rows not yet confirmed synced by the Android app (whether never delivered, or delivered with
     * an ack still outstanding — see {@code JobPosting.androidDeliveredAt}). Filtering on the flag
     * (set null by every create/update — see {@code JobPosting.markPendingAndroidSync}) rather than
     * on a timestamp cursor means a row becomes eligible the instant its transaction commits, with
     * no race against concurrent scraper batches still mid-transaction (unlike a
     * {@code discoveredAt > :since} comparison, where the cursor could advance past rows that
     * existed-but-weren't-committed-yet at query time).
     */
    @Query("SELECT j FROM JobPosting j WHERE j.androidSyncedAt IS NULL")
    List<JobPosting> findPendingAndroidSync();

    /** Marks rows as sent in a sync response, awaiting Android's ack — not yet confirmed synced. */
    @Modifying
    @Transactional
    @Query("UPDATE JobPosting j SET j.androidDeliveredAt = :now WHERE j.jobId IN :jobIds")
    void markAndroidDelivered(@Param("jobIds") List<String> jobIds, @Param("now") LocalDateTime now);

    /**
     * Confirms sync only for jobIds still marked "delivered" — a row that changed again after
     * delivery (its {@code androidDeliveredAt} reset to null by
     * {@code JobPosting.markPendingAndroidSync}) is silently skipped instead of being wrongly
     * confirmed for a stale version, so it naturally gets redelivered on the next response instead.
     */
    @Modifying
    @Transactional
    @Query("UPDATE JobPosting j SET j.androidSyncedAt = :now WHERE j.jobId IN :jobIds AND j.androidDeliveredAt IS NOT NULL")
    void confirmAndroidSynced(@Param("jobIds") List<String> jobIds, @Param("now") LocalDateTime now);

    /**
     * One-time backfill for rows created before the {@code user_id} column existed (Hibernate
     * {@code ddl-auto=update} adds the column but leaves existing rows NULL). No-op once every row
     * has a value. See {@code UserIdBackfillRunner}.
     */
    @Modifying
    @Transactional
    @Query("UPDATE JobPosting j SET j.userId = :userId WHERE j.userId IS NULL")
    int backfillMissingUserId(@Param("userId") String userId);

    /**
     * One-time backfill for {@code applied_at}, moved from the (former) {@code job_posting_applied}
     * secondary table into a plain column on {@code job_postings} — see {@code JobPosting} class doc
     * and {@code AppliedVacancyBackfillRunner}. Idempotent: only fills rows still NULL.
     */
    @Modifying
    @Transactional
    @Query(value = """
            UPDATE job_postings jp
            SET applied_at = legacy.applied_at
            FROM job_posting_applied legacy
            WHERE legacy.job_posting_id = jp.id
              AND jp.applied_at IS NULL
              AND legacy.applied_at IS NOT NULL
            """, nativeQuery = true)
    int backfillAppliedAtFromLegacyApplied();

    @Modifying
    @Transactional
    @Query(value = """
            WITH old AS (
                SELECT id FROM job_postings WHERE discovered_at < :cutoff
            ),
            del_skills AS (
                DELETE FROM vacancy_skills WHERE job_id IN (SELECT id FROM old)
            ),
            del_locs AS (
                DELETE FROM vacancy_locations WHERE job_id IN (SELECT id FROM old)
            )
            DELETE FROM job_postings WHERE id IN (SELECT id FROM old)
            """, nativeQuery = true)
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff);
}
