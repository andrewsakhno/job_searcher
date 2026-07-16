package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A single queued LLM request of any kind — CV-match scoring, CV generation, translate, or
 * Gemini-key verification (see {@code RateLimiterService.RequestType}). {@code id} is the jobId
 * for CV-match (natural per-job dedup/lookup key) or a random UUID for the other three types
 * (which allow repeat requests and are polled by request id, not jobId).
 */
@Entity
@Table(name = "llm_processing_queue")
public class LlmProcessingQueueEntry {

    @Id
    @Column(name = "id")
    private String id;

    @Column(name = "request_type")
    private String requestType;

    @Column(name = "job_id")
    private String jobId;

    @Column(name = "payload", columnDefinition = "TEXT")
    private String payload;

    @Column(name = "requested_at")
    private LocalDateTime requestedAt;

    public LlmProcessingQueueEntry() {}

    public LlmProcessingQueueEntry(String id, String requestType, String jobId, String payload, LocalDateTime requestedAt) {
        this.id = id;
        this.requestType = requestType;
        this.jobId = jobId;
        this.payload = payload;
        this.requestedAt = requestedAt;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getRequestType() { return requestType; }
    public void setRequestType(String requestType) { this.requestType = requestType; }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }

    public String getPayload() { return payload; }
    public void setPayload(String payload) { this.payload = payload; }

    public LocalDateTime getRequestedAt() { return requestedAt; }
    public void setRequestedAt(LocalDateTime requestedAt) { this.requestedAt = requestedAt; }
}
