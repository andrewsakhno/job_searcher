package com.jobsearcher.sync;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/** Uuid of an already-applied inbox record, kept for a retention window so a late duplicate (lost ack) is ignored instead of re-applied. */
@Entity
@Table(name = "sync_processed")
public class SyncProcessedId {

    @Id
    @Column(name = "uuid")
    private String uuid;

    @Column(name = "processed_at", nullable = false)
    private LocalDateTime processedAt;

    protected SyncProcessedId() {}

    public SyncProcessedId(String uuid, LocalDateTime processedAt) {
        this.uuid = uuid;
        this.processedAt = processedAt;
    }

    public String getUuid() { return uuid; }
    public LocalDateTime getProcessedAt() { return processedAt; }
}
