package com.jobsearcher.manager;

import com.jobsearcher.model.GeminiRequestQueueEntry;
import com.jobsearcher.repository.GeminiRequestQueueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Transactional wrapper around {@code gemini_request_queue}, the durable backing store for
 * {@link com.jobsearcher.service.RateLimiterService}'s persisted (translate/verify) request
 * queue. A row exists only while a request is waiting to be dequeued — it's removed the moment
 * the rate-limiter worker picks it up for execution, mirroring {@link CvMatchQueueManager}.
 */
@Service
@Transactional
public class GeminiRequestQueueManager {

    private final GeminiRequestQueueRepository repository;

    public GeminiRequestQueueManager(GeminiRequestQueueRepository repository) {
        this.repository = repository;
    }

    public void enqueue(String id, String requestType, String payload) {
        repository.save(new GeminiRequestQueueEntry(id, requestType, payload, LocalDateTime.now()));
    }

    public List<GeminiRequestQueueEntry> findAllOrdered() {
        return repository.findAllByOrderByRequestedAtAsc();
    }

    public void remove(String id) {
        repository.deleteById(id);
    }
}
