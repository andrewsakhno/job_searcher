package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinBotLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LinkedinBotLogRepository extends JpaRepository<LinkedinBotLog, Long> {

    /** Most recent bot activity first — for the debug JSON endpoint. */
    List<LinkedinBotLog> findAllByOrderByInsertedAtDesc(Pageable pageable);

    /** The confident-result row that spawned a given {@link com.jobsearcher.model.LinkedinReadyDraft}, so its send outcome can be closed back onto this log. */
    Optional<LinkedinBotLog> findByReadyDraftId(Long readyDraftId);
}
