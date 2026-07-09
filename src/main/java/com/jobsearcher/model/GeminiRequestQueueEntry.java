package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "gemini_request_queue")
public class GeminiRequestQueueEntry {

    @Id
    @Column(name = "id")
    private String id;

    @Column(name = "request_type")
    private String requestType;

    @Column(name = "payload", columnDefinition = "TEXT")
    private String payload;

    @Column(name = "requested_at")
    private LocalDateTime requestedAt;

    public GeminiRequestQueueEntry() {}

    public GeminiRequestQueueEntry(String id, String requestType, String payload, LocalDateTime requestedAt) {
        this.id = id;
        this.requestType = requestType;
        this.payload = payload;
        this.requestedAt = requestedAt;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getRequestType() { return requestType; }
    public void setRequestType(String requestType) { this.requestType = requestType; }

    public String getPayload() { return payload; }
    public void setPayload(String payload) { this.payload = payload; }

    public LocalDateTime getRequestedAt() { return requestedAt; }
    public void setRequestedAt(LocalDateTime requestedAt) { this.requestedAt = requestedAt; }
}
