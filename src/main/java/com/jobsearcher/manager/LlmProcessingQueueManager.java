package com.jobsearcher.manager;

import com.jobsearcher.model.LlmProcessingQueueEntry;
import com.jobsearcher.repository.LlmProcessingQueueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Transactional wrapper around {@code llm_processing_queue}, the durable backing store for every
 * queued LLM request — CV-match scoring, CV generation, translate, and Gemini-key verification
 * alike (see {@link com.jobsearcher.service.RateLimiterService}). A row exists only while a
 * request is waiting to be dequeued — it's removed the moment the worker picks it up for
 * execution.
 */
@Service
@Transactional
public class LlmProcessingQueueManager {

    private final LlmProcessingQueueRepository repository;

    public LlmProcessingQueueManager(LlmProcessingQueueRepository repository) {
        this.repository = repository;
    }

    public void enqueue(String id, String requestType, String jobId, String payload) {
        repository.save(new LlmProcessingQueueEntry(id, requestType, jobId, payload, LocalDateTime.now()));
    }

    public List<LlmProcessingQueueEntry> findAllOrdered() {
        return repository.findAllByOrderByRequestedAtAsc();
    }

    public boolean existsQueuedJob(String jobId, String requestType) {
        return repository.existsByJobIdAndRequestType(jobId, requestType);
    }

    public void remove(String id) {
        repository.deleteById(id);
    }

    public void clear() {
        repository.deleteAll();
    }
}
