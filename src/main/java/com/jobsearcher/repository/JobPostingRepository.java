package com.jobsearcher.repository;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.LinkStatus;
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

    /** Backs {@code RecommendedExpiryService} — every vacancy currently carrying the "recommended" flag. */
    List<JobPosting> findByRecommendedTrue();

    /** Backs the "Auto-apply marked" batch runner (see {@code ApplyFlowManager}/{@code chrome-extension/background.js}) — oldest-marked first, so a candidate's earliest picks are attempted first. */
    List<JobPosting> findByMarkedTrueOrderByMarkedAtAsc();

    Page<JobPosting> findByTitleContainingIgnoreCase(String title, Pageable pageable);

    /** {@code :csv} names must already exist in {@code skills} (see {@code SkillCanonicalizationService#resolveSkills}) — a name with no match, or one flagged {@code not_skill}, is silently skipped. */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO vacancy_skills (job_id, skill_id)
            SELECT jp.id, sk.id
            FROM job_postings jp,
                 unnest(string_to_array(:csv, ',')) AS s,
                 skills sk
            WHERE jp.job_id = :jobId
              AND LOWER(sk.name) = LOWER(TRIM(s))
              AND sk.not_skill = false
              AND NOT EXISTS (SELECT 1 FROM vacancy_skills WHERE job_id = jp.id)
              AND TRIM(s) <> ''
            """, nativeQuery = true)
    void updateSkillsIfMissing(@Param("jobId") String jobId, @Param("csv") String csv);

    /**
     * One-time migration step 1 of 2 (see {@code SkillNormalizationBackfillRunner}): seeds the
     * {@code skills} vocabulary table from the legacy {@code vacancy_skills.skill} text column
     * (left in place by Hibernate's additive {@code ddl-auto=update} after the {@code skill_id}
     * join column was introduced). Idempotent via {@code ON CONFLICT DO NOTHING}.
     */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO skills (name)
            SELECT DISTINCT skill FROM vacancy_skills WHERE skill IS NOT NULL
            ON CONFLICT (name) DO NOTHING
            """, nativeQuery = true)
    int seedSkillsVocabularyFromVacancySkills();

    /** Step 2 of 2: points every legacy {@code vacancy_skills} row at its now-seeded {@code skills} row. No-op once every row has a {@code skill_id}. */
    @Modifying
    @Transactional
    @Query(value = """
            UPDATE vacancy_skills vs
            SET skill_id = sk.id
            FROM skills sk
            WHERE sk.name = vs.skill AND vs.skill_id IS NULL
            """, nativeQuery = true)
    int backfillSkillIdOnVacancySkills();

    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO vacancy_roles (job_id, role)
            SELECT jp.id, TRIM(s)
            FROM job_postings jp,
                 unnest(string_to_array(:csv, ',')) AS s
            WHERE jp.job_id = :jobId
              AND NOT EXISTS (SELECT 1 FROM vacancy_roles WHERE job_id = jp.id)
              AND TRIM(s) <> ''
            """, nativeQuery = true)
    void updateRolesIfMissing(@Param("jobId") String jobId, @Param("csv") String csv);

    /** {@code vacancy_roles} equivalent of the (retired) skill-casing dedupe — skills are deduped structurally now via the {@code skills} table's unique name, see {@code SkillCanonicalizationService}. */
    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM vacancy_roles WHERE ctid IN (
                SELECT ctid FROM (
                    SELECT ctid, ROW_NUMBER() OVER (PARTITION BY job_id, LOWER(TRIM(role)) ORDER BY role) AS rn
                    FROM vacancy_roles
                ) ranked WHERE rn > 1
            )
            """, nativeQuery = true)
    int dedupeRoleCasingPerJob();

    /** Step 2 of 2, for {@code vacancy_roles}: rewrites every role to the spelling with the most occurrences among its case/whitespace variants. */
    @Modifying
    @Transactional
    @Query(value = """
            WITH counts AS (
                SELECT role, COUNT(*) AS cnt, LOWER(TRIM(role)) AS norm
                FROM vacancy_roles GROUP BY role
            ),
            canonical AS (
                SELECT DISTINCT ON (norm) norm, role AS canon
                FROM counts
                ORDER BY norm, cnt DESC, role ASC
            )
            UPDATE vacancy_roles vr
            SET role = c.canon
            FROM canonical c
            WHERE LOWER(TRIM(vr.role)) = c.norm AND vr.role <> c.canon
            """, nativeQuery = true)
    int canonicalizeRoleCasing();

    /**
     * Cheap DB-side prefilter for cross-source duplicate detection — matches on host+path only
     * (query string and fragment stripped, see {@link com.jobsearcher.util.UrlCanonicalizer#hostPathKey}),
     * so it is NOT itself the duplicate verdict: several ATSes (Greenhouse's {@code gh_jid}, Indeed's
     * {@code jk}, ...) put the one thing that actually distinguishes two postings in the query
     * string, so two unrelated jobs on the same apply host (e.g. every CoreWeave opening under
     * {@code coreweave.com/careers/job}) legitimately share this key. Callers (see
     * {@code JobSearchAgentService.resolveDuplicateOf}) must re-check each candidate's full URL via
     * {@link com.jobsearcher.util.UrlCanonicalizer#canonicalize} before accepting a match — and must
     * treat more than one surviving candidate as ambiguous (don't guess) rather than picking one.
     * Title+company is deliberately NOT matched on here either: the same company can post genuinely
     * distinct openings (different teams/requisitions) under an identical title, which title+company
     * matching flagged as false-positive duplicates.
     */
    @Query(value = """
            SELECT job_id AS jobId, url AS url FROM job_postings
            WHERE job_id <> :jobId
              AND duplicate_of IS NULL
              AND url IS NOT NULL AND url <> ''
              AND LOWER(regexp_replace(regexp_replace(url, '[?#].*$', ''), '/+$', '')) = :hostPathKey
            ORDER BY discovered_at ASC
            """, nativeQuery = true)
    List<UrlCandidate> findUrlCandidatesByHostPath(@Param("hostPathKey") String hostPathKey,
                                                    @Param("jobId") String jobId);

    interface UrlCandidate {
        String getJobId();
        String getUrl();
    }

    /**
     * Heuristic candidates for the case URL-based matching can't catch at all: the same role
     * reposted under a brand-new listing (new site-internal ID, new URL) rather than re-scraped
     * under its original one. Deliberately conservative — same company AND same normalized title,
     * restricted to still-active (not dismissed, not already flagged {@code duplicate_of}) rows, and
     * only surfaced when the URLs actually differ (an identical URL is already handled, correctly,
     * by the exact-match path above). Meant for manual review, not auto-merging: unlike URL equality,
     * "same company + same title" is not proof of duplication (see the note above), just a strong
     * enough signal to flag for a human.
     */
    @Query(value = """
            SELECT a.job_id AS jobIdA, b.job_id AS jobIdB,
                   a.company AS company, a.title AS title,
                   a.url AS urlA, b.url AS urlB,
                   a.discovered_at AS discoveredAtA, b.discovered_at AS discoveredAtB
            FROM job_postings a
            JOIN job_postings b
              ON a.company = b.company
             AND LOWER(TRIM(a.title)) = LOWER(TRIM(b.title))
             AND a.job_id < b.job_id
            WHERE (a.dismissed IS NULL OR a.dismissed = false)
              AND (b.dismissed IS NULL OR b.dismissed = false)
              AND a.duplicate_of IS NULL AND b.duplicate_of IS NULL
              AND a.company IS NOT NULL AND a.company <> ''
              AND a.title IS NOT NULL AND a.title <> ''
              AND LOWER(regexp_replace(regexp_replace(a.url, '[?#].*$', ''), '/+$', '')) <>
                  LOWER(regexp_replace(regexp_replace(b.url, '[?#].*$', ''), '/+$', ''))
            ORDER BY GREATEST(a.discovered_at, b.discovered_at) DESC
            """, nativeQuery = true)
    List<PossibleRepostDuplicate> findPossibleRepostDuplicates();

    interface PossibleRepostDuplicate {
        String getJobIdA();
        String getJobIdB();
        String getCompany();
        String getTitle();
        String getUrlA();
        String getUrlB();
        LocalDateTime getDiscoveredAtA();
        LocalDateTime getDiscoveredAtB();
    }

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

    @Query("""
            SELECT DISTINCT j.subSource FROM JobPosting j
            WHERE (:keyword = '' OR LOWER(j.title) LIKE CONCAT('%', LOWER(:keyword), '%'))
              AND j.subSource IS NOT NULL AND j.subSource <> ''
            """)
    List<String> findDistinctSubSources(@Param("keyword") String keyword);

    @Query(value = """
            SELECT DISTINCT vl.location FROM vacancy_locations vl
            JOIN job_postings jp ON jp.id = vl.job_id
            WHERE (:keyword = '' OR jp.title ILIKE '%' || :keyword || '%')
              AND vl.location IS NOT NULL AND vl.location <> ''
            """, nativeQuery = true)
    List<String> findDistinctLocations(@Param("keyword") String keyword);

    @Query("""
            SELECT DISTINCT s.name FROM JobPosting j
            JOIN j.skills s
            WHERE (:keyword = '' OR LOWER(j.title) LIKE CONCAT('%', LOWER(:keyword), '%'))
            """)
    List<String> findDistinctSkills(@Param("keyword") String keyword);

    @Query("""
            SELECT s.name AS skill, j.title AS title, j.description AS description FROM JobPosting j
            JOIN j.skills s
            WHERE (j.dismissed IS NULL OR j.dismissed = false)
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
     * an ack still outstanding, or changed again since the last confirmed version — see
     * {@code JobPosting.androidDeliveredAt}/{@code androidSyncedAt}). Compares against
     * {@code lastModifiedAt} directly rather than a flag some Java write path resets, because
     * {@code lastModifiedAt} itself is kept current for *any* write to the row — including ones
     * that bypass this entity entirely — by a Postgres trigger (see
     * {@code JobPostingSyncTriggerService}), so a row becomes eligible the instant its transaction
     * commits regardless of what wrote it, with no race against concurrent scraper batches still
     * mid-transaction (unlike a {@code discoveredAt > :since} comparison, where the cursor could
     * advance past rows that existed-but-weren't-committed-yet at query time).
     */
    @Query("SELECT j FROM JobPosting j WHERE j.androidSyncedAt IS NULL OR j.lastModifiedAt > j.androidSyncedAt")
    List<JobPosting> findPendingAndroidSync();

    /**
     * Marks rows as sent in a sync response, awaiting Android's ack — not yet confirmed synced.
     * Stamps {@code androidDeliveredAt} with the row's own current {@code lastModifiedAt} (a content
     * version marker) rather than {@code now()}, so {@link #confirmAndroidSynced} can later tell
     * whether the row changed again after this exact delivery.
     */
    @Modifying
    @Transactional
    @Query("UPDATE JobPosting j SET j.androidDeliveredAt = j.lastModifiedAt WHERE j.jobId IN :jobIds")
    void markAndroidDelivered(@Param("jobIds") List<String> jobIds);

    /**
     * Confirms sync only for jobIds whose delivered version is still current — a row that changed
     * again after delivery (its {@code lastModifiedAt} — bumped by the DB trigger for any writer,
     * not just this app — now newer than what was delivered) is silently skipped instead of being
     * wrongly confirmed for a stale version, so it naturally gets redelivered on the next response
     * instead.
     */
    @Modifying
    @Transactional
    @Query("UPDATE JobPosting j SET j.androidSyncedAt = j.androidDeliveredAt " +
           "WHERE j.jobId IN :jobIds AND j.androidDeliveredAt IS NOT NULL AND j.androidDeliveredAt >= j.lastModifiedAt")
    void confirmAndroidSynced(@Param("jobIds") List<String> jobIds);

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

    /**
     * {@code del_skills} only removes the {@code vacancy_skills} link row for the purged vacancy —
     * the referenced {@code skills} vocabulary row is never touched, so the skill itself survives
     * (see {@link com.jobsearcher.model.Skill}).
     */
    @Modifying
    @Transactional
    @Query(value = """
            WITH old AS (
                SELECT id FROM job_postings WHERE discovered_at < :cutoff
            ),
            del_skills AS (
                DELETE FROM vacancy_skills WHERE job_id IN (SELECT id FROM old)
            ),
            del_roles AS (
                DELETE FROM vacancy_roles WHERE job_id IN (SELECT id FROM old)
            ),
            del_locs AS (
                DELETE FROM vacancy_locations WHERE job_id IN (SELECT id FROM old)
            )
            DELETE FROM job_postings WHERE id IN (SELECT id FROM old)
            """, nativeQuery = true)
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff);

    /**
     * Batch for {@code LinkCheckerService}: active (not dismissed, not applied) rows never checked
     * or last checked before {@code staleBefore}, oldest/never-checked first so a backlog drains in
     * order instead of the same few rows starving the rest.
     */
    @Query("""
            SELECT j FROM JobPosting j
            WHERE (j.dismissed IS NULL OR j.dismissed = false)
              AND j.appliedAt IS NULL
              AND (j.linkCheckedAt IS NULL OR j.linkCheckedAt < :staleBefore)
            ORDER BY j.linkCheckedAt ASC NULLS FIRST
            """)
    List<JobPosting> findStaleLinkChecks(@Param("staleBefore") LocalDateTime staleBefore, Pageable pageable);

    /** Bulk JPQL update — bypasses {@code JobPosting.markPendingAndroidSync} so a routine link check never forces an Android resync (see that method's doc). */
    @Modifying
    @Transactional
    @Query("UPDATE JobPosting j SET j.linkStatus = :status, j.linkCheckedAt = :checkedAt WHERE j.id = :id")
    void updateLinkStatus(@Param("id") Long id, @Param("status") LinkStatus status, @Param("checkedAt") LocalDateTime checkedAt);

    /**
     * Batch for {@code VectorMatchRescoreScheduler}: already-scored rows whose
     * {@code cv_match_vector_algo_version} is behind {@code VectorMatchService.ALGO_VERSION} (or predates
     * that column entirely), oldest-computed first.
     */
    @Query("""
            SELECT j FROM JobPosting j
            WHERE j.cvMatchVectorScore IS NOT NULL
              AND (j.cvMatchVectorAlgoVersion IS NULL OR j.cvMatchVectorAlgoVersion < :version)
            ORDER BY j.cvMatchVectorComputedAt ASC NULLS FIRST
            """)
    List<JobPosting> findStaleVectorMatchScores(@Param("version") int version, Pageable pageable);

    /**
     * Batch for {@code VectorMatchBackfillScheduler}: jobs never vector-matched, or whose last attempt
     * ended in {@code VectorMatchService.NotComputable} (score still null but {@code
     * cv_match_vector_computed_at} stamped) longer ago than {@code retryBefore} — so a permanently
     * uncomputable job (no skills, no candidate profile, ...) isn't retried every sweep, but a
     * transient failure (e.g. a config fixed later) eventually gets another attempt. Never-attempted
     * rows (computed_at IS NULL) sort first, then most recently discovered.
     */
    @Query("""
            SELECT j FROM JobPosting j
            WHERE j.cvMatchVectorScore IS NULL
              AND (j.cvMatchVectorComputedAt IS NULL OR j.cvMatchVectorComputedAt < :retryBefore)
            ORDER BY j.cvMatchVectorComputedAt ASC NULLS FIRST, j.discoveredAt DESC
            """)
    List<JobPosting> findUnscoredForVectorMatch(@Param("retryBefore") LocalDateTime retryBefore, Pageable pageable);

    /**
     * Batch for {@code DescriptionBackfillScheduler}: live, non-dismissed jobs with no description text,
     * never attempted or last attempted before {@code retryBefore} (so a source that never yields a
     * description isn't refetched every tick). Never-attempted rows first, then most recently discovered.
     */
    @Query("""
            SELECT j FROM JobPosting j
            WHERE (j.description IS NULL OR j.description = '')
              AND j.url IS NOT NULL
              AND (j.dismissed IS NULL OR j.dismissed = false)
              AND j.linkStatus NOT IN :deadStatuses
              AND (j.descriptionFetchAttemptedAt IS NULL OR j.descriptionFetchAttemptedAt < :retryBefore)
            ORDER BY j.descriptionFetchAttemptedAt ASC NULLS FIRST, j.discoveredAt DESC
            """)
    List<JobPosting> findMissingDescription(@Param("deadStatuses") List<LinkStatus> deadStatuses,
                                            @Param("retryBefore") LocalDateTime retryBefore,
                                            Pageable pageable);
}
