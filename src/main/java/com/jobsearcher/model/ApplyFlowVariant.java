package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDateTime;

/**
 * An additional, domain-keyed replay variant for a platform that already has a default {@link
 * ApplyFlow} — e.g. a platform whose apply button sometimes stays on an internal 1-click modal and
 * sometimes redirects to a different domain (an external ATS) depending on the employer. Structural
 * twin of {@link ApplyFlow}, kept as its own table (rather than widening {@code apply_flows}'
 * uniqueness) so the existing default-flow table/constraint never needs an in-place schema change on
 * a populated table.
 *
 * <p>Created only when a finished recording's landing domain differs from the domain recording
 * started on for that session (see {@code ApplyFlowManager#finishRecording}) — the default {@link
 * ApplyFlow} row for the platform is left untouched in that case. Resolved at replay time by {@code
 * ApplyFlowManager#findByPlatformKeyAndDomain}, which falls back to the default flow when no variant
 * matches the landing domain.
 */
@Entity
@Table(name = "apply_flow_variants", uniqueConstraints = @UniqueConstraint(columnNames = {"platform_key", "domain"}))
public class ApplyFlowVariant {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "platform_key", nullable = false)
    private String platformKey;

    @Column(name = "domain", nullable = false)
    private String domain;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private ApplyFlowStatus status = ApplyFlowStatus.ACTIVE;

    @Column(name = "version", nullable = false)
    private int version = 1;

    @Column(name = "steps_json", columnDefinition = "TEXT", nullable = false)
    private String stepsJson;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "last_used_at")
    private LocalDateTime lastUsedAt;

    @Column(name = "last_broken_at")
    private LocalDateTime lastBrokenAt;

    @Column(name = "broken_step_index")
    private Integer brokenStepIndex;

    protected ApplyFlowVariant() {}

    public ApplyFlowVariant(String platformKey, String domain, String stepsJson) {
        this.platformKey = platformKey;
        this.domain = domain;
        this.stepsJson = stepsJson;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getPlatformKey() { return platformKey; }

    public String getDomain() { return domain; }

    public ApplyFlowStatus getStatus() { return status; }
    public void setStatus(ApplyFlowStatus status) { this.status = status; }

    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }

    public String getStepsJson() { return stepsJson; }
    public void setStepsJson(String stepsJson) { this.stepsJson = stepsJson; }

    public LocalDateTime getCreatedAt() { return createdAt; }

    public LocalDateTime getLastUsedAt() { return lastUsedAt; }
    public void setLastUsedAt(LocalDateTime lastUsedAt) { this.lastUsedAt = lastUsedAt; }

    public LocalDateTime getLastBrokenAt() { return lastBrokenAt; }
    public void setLastBrokenAt(LocalDateTime lastBrokenAt) { this.lastBrokenAt = lastBrokenAt; }

    public Integer getBrokenStepIndex() { return brokenStepIndex; }
    public void setBrokenStepIndex(Integer brokenStepIndex) { this.brokenStepIndex = brokenStepIndex; }
}
