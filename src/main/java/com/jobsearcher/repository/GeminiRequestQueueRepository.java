package com.jobsearcher.repository;

import com.jobsearcher.model.GeminiRequestQueueEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface GeminiRequestQueueRepository extends JpaRepository<GeminiRequestQueueEntry, String> {
    List<GeminiRequestQueueEntry> findAllByOrderByRequestedAtAsc();
}
