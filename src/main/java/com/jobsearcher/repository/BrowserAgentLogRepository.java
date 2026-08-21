package com.jobsearcher.repository;

import com.jobsearcher.model.BrowserAgentLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BrowserAgentLogRepository extends JpaRepository<BrowserAgentLog, Long> {

    /** Most recent first — for a future debug view, same shape as {@code LinkedinBotLogRepository#findAllByOrderByInsertedAtDesc}. */
    List<BrowserAgentLog> findAllByOrderByCreatedAtDesc(Pageable pageable);
}
