package com.jobsearcher.repository;

import com.jobsearcher.model.GeneratedCv;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface GeneratedCvRepository extends JpaRepository<GeneratedCv, Long> {

    Optional<GeneratedCv> findByJobId(String jobId);

    void deleteByJobId(String jobId);

    /** jobIds with a usable generated CV; NULL status predates the ERROR state and counts as OK. */
    @Query("select g.jobId from GeneratedCv g where g.status is null or g.status = 'OK'")
    List<String> findAllJobIds();

    @Query("select g.jobId from GeneratedCv g where g.status = 'ERROR'")
    List<String> findErrorJobIds();
}
