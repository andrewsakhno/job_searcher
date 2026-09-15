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
 * One durable command dispatched from an external MCP client's {@code apply_flow_*} tool calls (see
 * {@code com.jobsearcher.mcp.ExtensionMcpConfig}) to the Chrome extension's side panel — the
 * apply-flow-specific counterpart to {@link ChatControlCommand}. Routed by {@code tabId} rather than a
 * LinkedIn {@code threadId}: unlike a chat command, which must find an already-open conversation tab by
 * matching its URL, an apply-flow command either creates the tab itself ({@code OPEN_VACANCY}, {@code
 * tabId} null until the side panel reports one back) or already knows exactly which tab to act on from
 * a previous {@code OPEN_VACANCY} result — no URL-matching lookup needed.
 */
@Entity
@Table(name = "apply_flow_commands")
public class ApplyFlowCommand {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** {@code OPEN_VACANCY}, {@code READ_PAGE}, or {@code EXECUTE_STEP} — kept as a string, not an enum, so a future command kind needs no migration. */
    @Column(name = "type", nullable = false)
    private String type;

    /** Null only for {@code OPEN_VACANCY}, which doesn't have a tab yet — every other command targets a specific already-open tab. */
    @Column(name = "tab_id")
    private Long tabId;

    @Column(name = "payload_json", columnDefinition = "TEXT")
    private String payloadJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private ApplyFlowCommandStatus status = ApplyFlowCommandStatus.PENDING;

    @Column(name = "result_json", columnDefinition = "TEXT")
    private String resultJson;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    protected ApplyFlowCommand() {}

    public ApplyFlowCommand(String type, Long tabId, String payloadJson) {
        this.type = type;
        this.tabId = tabId;
        this.payloadJson = payloadJson;
        this.createdAt = LocalDateTime.now();
    }

    public void complete(ApplyFlowCommandStatus status, String resultJson) {
        this.status = status;
        this.resultJson = resultJson;
        this.completedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getType() { return type; }

    public Long getTabId() { return tabId; }

    public String getPayloadJson() { return payloadJson; }

    public ApplyFlowCommandStatus getStatus() { return status; }
    public void setStatus(ApplyFlowCommandStatus status) { this.status = status; }

    public String getResultJson() { return resultJson; }

    public LocalDateTime getCreatedAt() { return createdAt; }

    public LocalDateTime getCompletedAt() { return completedAt; }
}
