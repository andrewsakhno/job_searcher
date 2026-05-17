package com.jobsearcher.repository;

import com.jobsearcher.model.JobPosting;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JobPostingRepository extends JpaRepository<JobPosting, String> {

    Page<JobPosting> findByTitleContainingIgnoreCase(String title, Pageable pageable);

    @Modifying
    @Query("UPDATE JobPosting j SET j.skills = :skills WHERE j.jobId = :jobId AND (j.skills IS NULL OR j.skills = '')")
    void updateSkillsIfMissing(@Param("jobId") String jobId, @Param("skills") String skills);
}
