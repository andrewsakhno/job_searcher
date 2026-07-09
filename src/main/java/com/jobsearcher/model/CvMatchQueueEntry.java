package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "cv_match_queue")
public class CvMatchQueueEntry {

    @Id
    @Column(name = "job_id")
    private String jobId;

    @Column(name = "requested_at")
    private LocalDateTime requestedAt;

    public CvMatchQueueEntry() {}

    public CvMatchQueueEntry(String jobId, LocalDateTime requestedAt) {
        this.jobId = jobId;
        this.requestedAt = requestedAt;
    }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }

    public LocalDateTime getRequestedAt() { return requestedAt; }
    public void setRequestedAt(LocalDateTime requestedAt) { this.requestedAt = requestedAt; }
}
