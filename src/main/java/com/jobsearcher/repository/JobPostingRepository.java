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
            SELECT s FROM JobPosting j
            JOIN j.skillList s
            WHERE (j.dismissed IS NULL OR j.dismissed = false)
              AND s IS NOT NULL AND s <> ''
            """)
    List<String> findActiveSkillTokens();

    @Query("""
            SELECT s FROM JobPosting j
            JOIN j.skillList s
            WHERE j.discoveredAt >= :since
              AND s IS NOT NULL AND s <> ''
            """)
    List<String> findSkillTokensDiscoveredSince(@Param("since") LocalDateTime since);

    @Query("SELECT j FROM JobPosting j WHERE j.discoveredAt > :since " +
           "OR (j.lastModifiedAt IS NOT NULL AND j.lastModifiedAt > :since) " +
           "OR (j.cvMatchComputedAt IS NOT NULL AND j.cvMatchComputedAt > :since)")
    List<JobPosting> findSyncDelta(@Param("since") LocalDateTime since);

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
