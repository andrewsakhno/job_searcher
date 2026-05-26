package com.jobsearcher.repository;

import com.jobsearcher.model.SearchRun;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SearchRunRepository extends JpaRepository<SearchRun, Long> {
    Optional<SearchRun> findTopByOrderByRunAtDesc();
}
