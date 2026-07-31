package com.jobsearcher.repository;

import com.jobsearcher.model.GeneratedCoverLetter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface GeneratedCoverLetterRepository extends JpaRepository<GeneratedCoverLetter, Long> {

    Optional<GeneratedCoverLetter> findByJobId(String jobId);

    void deleteByJobId(String jobId);

    /** jobIds with a usable generated cover letter; NULL status predates the ERROR state and counts as OK. */
    @Query("select g.jobId from GeneratedCoverLetter g where g.status is null or g.status = 'OK'")
    List<String> findAllJobIds();

    @Query("select g.jobId from GeneratedCoverLetter g where g.status = 'ERROR'")
    List<String> findErrorJobIds();

    /** jobIds of usable letters (status OK/NULL) whose rendered PDF failed the readability check. */
    @Query("select g.jobId from GeneratedCoverLetter g where g.atsWarning is not null and (g.status is null or g.status = 'OK')")
    List<String> findAtsWarningJobIds();
}
