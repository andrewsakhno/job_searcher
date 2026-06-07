package com.jobsearcher.repository;

import com.jobsearcher.model.ArchivedJobPosting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ArchivedJobPostingRepository extends JpaRepository<ArchivedJobPosting, Long> {

    Optional<ArchivedJobPosting> findByJobId(String jobId);

    @Query("SELECT a.jobId FROM ArchivedJobPosting a WHERE a.jobId IN :ids")
    List<String> findExistingIds(@Param("ids") List<String> ids);
}
