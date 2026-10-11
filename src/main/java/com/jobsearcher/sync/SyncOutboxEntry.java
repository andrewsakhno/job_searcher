package com.jobsearcher.sync;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * A record waiting to be delivered to one peer. Stays here until that peer acks it; only then is it
 * deleted (no change journal is kept). {@code origin} is {@code "peer"} for records that merely
 * echo a change applied from that peer — they are not the server's own edits and so never count as
 * a conflicting pending change.
 */
@Entity
@Table(name = "sync_outbox", indexes = {
        @Index(name = "ix_sync_outbox_peer_seq", columnList = "peer,seq"),
        @Index(name = "ix_sync_outbox_peer_entity_key", columnList = "peer,entity,entity_key"),
        @Index(name = "ix_sync_outbox_entity_key", columnList = "entity,entity_key")
})
public class SyncOutboxEntry {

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

    @Column(name = "origin")
    private String origin;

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
    public String getOrigin() { return origin; }
    public void setOrigin(String origin) { this.origin = origin; }
}
