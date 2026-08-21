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
 * One durable command dispatched from an external MCP client's {@code chat_send_message} tool call
 * (see {@code com.jobsearcher.mcp.ExtensionMcpConfig}) to the Chrome extension's side panel — the
 * persisted counterpart to {@code ExtensionDebugCommandService}'s purely in-memory queue, which is
 * deliberately non-durable since it only ever serves Claude Code's own short-lived debugging tools.
 * This one backs a feature an external model may drive over many sequential turns, so a row here
 * survives a server restart and lets a side panel that (re)connects mid-conversation catch up on
 * anything it missed (see {@code ChatControlBridgeService#pendingCatchup}) instead of the command
 * simply being lost, the way an in-memory-only queue would lose it.
 */
@Entity
@Table(name = "chat_control_commands")
public class ChatControlCommand {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** e.g. {@code "SEND_MESSAGE"} — the only type today, kept as a string (not an enum) so a future command kind needs no migration. */
    @Column(name = "type", nullable = false)
    private String type;

    @Column(name = "thread_id", nullable = false)
    private String threadId;

    /** Extra fields the side panel needs to execute this command (e.g. {@code {"text": "..."}}), serialized as JSON. */
    @Column(name = "payload_json", columnDefinition = "TEXT")
    private String payloadJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private ChatControlCommandStatus status = ChatControlCommandStatus.PENDING;

    /** Set once {@link #status} leaves {@link ChatControlCommandStatus#PENDING} — the side panel's reported result (or an error description), serialized as JSON. */
    @Column(name = "result_json", columnDefinition = "TEXT")
    private String resultJson;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    protected ChatControlCommand() {}

    public ChatControlCommand(String type, String threadId, String payloadJson) {
        this.type = type;
        this.threadId = threadId;
        this.payloadJson = payloadJson;
        this.createdAt = LocalDateTime.now();
    }

    public void complete(ChatControlCommandStatus status, String resultJson) {
        this.status = status;
        this.resultJson = resultJson;
        this.completedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getType() { return type; }

    public String getThreadId() { return threadId; }

    public String getPayloadJson() { return payloadJson; }

    public ChatControlCommandStatus getStatus() { return status; }
    public void setStatus(ChatControlCommandStatus status) { this.status = status; }

    public String getResultJson() { return resultJson; }

    public LocalDateTime getCreatedAt() { return createdAt; }

    public LocalDateTime getCompletedAt() { return completedAt; }
}
