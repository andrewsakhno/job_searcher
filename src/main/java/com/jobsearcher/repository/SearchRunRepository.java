package com.jobsearcher.repository;

import com.jobsearcher.model.SearchRun;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SearchRunRepository extends JpaRepository<SearchRun, Long> {
}
