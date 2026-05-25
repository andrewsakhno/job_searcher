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

import java.util.Optional;

public interface JobPostingRepository extends JpaRepository<JobPosting, String>, JpaSpecificationExecutor<JobPosting> {

    Page<JobPosting> findByTitleContainingIgnoreCase(String title, Pageable pageable);

    @Modifying
    @Transactional
    @Query("UPDATE JobPosting j SET j.skills = :skills WHERE j.jobId = :jobId AND (j.skills IS NULL OR j.skills = '')")
    void updateSkillsIfMissing(@Param("jobId") String jobId, @Param("skills") String skills);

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
}
