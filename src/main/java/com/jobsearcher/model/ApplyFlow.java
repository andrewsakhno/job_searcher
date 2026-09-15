package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One recorded, replayable "fill out the application form" step sequence for an ATS platform (see
 * {@code AtsPlatformDetector}) or, when the platform isn't a recognized one, for a single company's own
 * domain. Recorded once by an external model driving the Chrome extension via the {@code apply_flow_*}
 * MCP tools ({@code ExtensionMcpConfig}), then replayed deterministically by {@code
 * background.js}'s {@code ApplyFlowRun} for every other marked vacancy on the same platform — no LLM
 * call on the replay path. Supersedes the old "Flow" auto-apply button's single-field-mapping approach
 * ({@code ExtensionSite}/{@code ExtensionFieldSelector}, still used as-is by the unrelated "Page
 * markups" one-click fill) with an ordered, multi-step sequence that can represent a multi-page apply
 * wizard.
 *
 * <p>{@code stepsJson} is a JSON array of {@link ApplyFlowStep}, serialized/deserialized by {@code
 * ApplyFlowManager} — kept as one TEXT column rather than a child table since a step is never queried
 * on its own, only ever read/written as the whole ordered sequence.
 */
@Entity
@Table(name = "apply_flows")
public class ApplyFlow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "platform_key", nullable = false, unique = true)
    private String platformKey;

    /** The actual host last recorded/replayed against — diagnostic only, never the lookup key (see {@code platformKey}). */
    @Column(name = "domain", nullable = false)
    private String domain;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private ApplyFlowStatus status = ApplyFlowStatus.ACTIVE;

    /** Bumped every time recording/repair replaces the step sequence — diagnostic only, nothing branches on its value yet. */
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

    /** Index into the step list a replay halted on — set alongside {@link ApplyFlowStatus#BROKEN}, cleared once repaired back to {@link ApplyFlowStatus#ACTIVE}. */
    @Column(name = "broken_step_index")
    private Integer brokenStepIndex;

    protected ApplyFlow() {}

    public ApplyFlow(String platformKey, String domain, String stepsJson) {
        this.platformKey = platformKey;
        this.domain = domain;
        this.stepsJson = stepsJson;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getPlatformKey() { return platformKey; }

    public String getDomain() { return domain; }
    public void setDomain(String domain) { this.domain = domain; }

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
