package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/** One invocation of an MCP tool by an external client; the raw event behind the {@code /mcp-stats} page. */
@Entity
@Table(name = "mcp_tool_calls", indexes = {
        @Index(name = "idx_mcp_tool_calls_name_time", columnList = "tool_name, called_at")
})
public class McpToolCall {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tool_name", nullable = false)
    private String toolName;

    @Column(name = "called_at", nullable = false)
    private LocalDateTime calledAt;

    @Column(name = "success", nullable = false)
    private boolean success;

    public McpToolCall() {}

    public McpToolCall(String toolName, LocalDateTime calledAt, boolean success) {
        this.toolName = toolName;
        this.calledAt = calledAt;
        this.success = success;
    }

    public Long getId() { return id; }
    public String getToolName() { return toolName; }
    public LocalDateTime getCalledAt() { return calledAt; }
    public boolean isSuccess() { return success; }
}
