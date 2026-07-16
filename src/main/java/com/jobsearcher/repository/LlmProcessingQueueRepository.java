package com.jobsearcher.repository;

import com.jobsearcher.model.LlmProcessingQueueEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LlmProcessingQueueRepository extends JpaRepository<LlmProcessingQueueEntry, String> {
    List<LlmProcessingQueueEntry> findAllByOrderByRequestedAtAsc();
    boolean existsByJobIdAndRequestType(String jobId, String requestType);
}
