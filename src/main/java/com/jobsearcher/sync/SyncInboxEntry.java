package com.jobsearcher.sync;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/** A record received from a peer and acked, awaiting the offline {@link SyncInboxProcessor}. {@code uuid} is unique so a re-sent record is never stored twice. */
@Entity
@Table(name = "sync_inbox", indexes = {
        @Index(name = "ix_sync_inbox_entity_key", columnList = "entity,entity_key")
})
public class SyncInboxEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long seq;

    @Column(name = "uuid", nullable = false, unique = true)
    private String uuid;

    @Column(name = "peer", nullable = false)
    private String peer;

    @Column(name = "entity", nullable = false)
    private String entity;

    @Column(name = "entity_key", nullable = false)
    private String entityKey;

    @Column(name = "kind", nullable = false)
    private String kind;

    @Column(name = "ts", nullable = false)
    private long ts;

    @Column(name = "payload", columnDefinition = "TEXT")
    private String payload;

    /** Failed processing attempts; a record that keeps failing is discarded so it can't block the queue. */
    @Column(name = "attempts")
    private Integer attempts;

    public Long getSeq() { return seq; }
    public String getUuid() { return uuid; }
    public void setUuid(String uuid) { this.uuid = uuid; }
    public String getPeer() { return peer; }
    public void setPeer(String peer) { this.peer = peer; }
    public String getEntity() { return entity; }
    public void setEntity(String entity) { this.entity = entity; }
    public String getEntityKey() { return entityKey; }
    public void setEntityKey(String entityKey) { this.entityKey = entityKey; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public long getTs() { return ts; }
    public void setTs(long ts) { this.ts = ts; }
    public String getPayload() { return payload; }
    public void setPayload(String payload) { this.payload = payload; }
    public int getAttempts() { return attempts == null ? 0 : attempts; }
    public void setAttempts(int attempts) { this.attempts = attempts; }
}
