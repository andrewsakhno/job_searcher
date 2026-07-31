package com.jobsearcher.repository;

import com.jobsearcher.model.CandidateProject;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** CRUD for {@link CandidateProject} — the parsed-from-master-CV project catalog. */
public interface CandidateProjectRepository extends JpaRepository<CandidateProject, Long> {

    /** Every project, in insertion order (the order the LLM found them in the master CV). */
    List<CandidateProject> findAllByOrderByIdAsc();
}
