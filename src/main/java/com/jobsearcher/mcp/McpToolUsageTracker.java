package com.jobsearcher.mcp;

import com.jobsearcher.model.McpToolCall;
import com.jobsearcher.repository.McpToolCallRepository;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Records every MCP tool invocation and aggregates them for the {@code /mcp-stats} page. */
@Component
public class McpToolUsageTracker {

    private static final Logger log = LoggerFactory.getLogger(McpToolUsageTracker.class);
    private static final long WEEK_DAYS = 7;
    private static final long MONTH_DAYS = 30;
    private static final long YEAR_DAYS = 365;

    public record ToolUsage(String toolName, LocalDateTime lastUsedAt, long lastWeek, long lastMonth,
                            long lastYear, long total) {}

    private final McpToolCallRepository repository;

    public McpToolUsageTracker(McpToolCallRepository repository) {
        this.repository = repository;
    }

    /** Wraps a tool spec so each call is recorded; a recording failure never affects the tool result. */
    public McpServerFeatures.SyncToolSpecification track(McpServerFeatures.SyncToolSpecification spec) {
        String name = spec.tool().name();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(spec.tool())
                .callHandler((exchange, request) -> {
                    boolean success = false;
                    try {
                        McpSchema.CallToolResult result = spec.callHandler().apply(exchange, request);
                        success = result == null || !Boolean.TRUE.equals(result.isError());
                        return result;
                    } finally {
                        record(name, success);
                    }
                })
                .build();
    }

    private void record(String toolName, boolean success) {
        try {
            repository.save(new McpToolCall(toolName, LocalDateTime.now(), success));
        } catch (RuntimeException e) {
            log.warn("Failed to record MCP tool call {}: {}", toolName, e.getMessage());
        }
    }

    public List<ToolUsage> usage() {
        LocalDateTime now = LocalDateTime.now();
        List<ToolUsage> result = new ArrayList<>();
        for (Object[] row : repository.aggregate(now.minusDays(WEEK_DAYS), now.minusDays(MONTH_DAYS),
                now.minusDays(YEAR_DAYS))) {
            Object last = row[1];
            LocalDateTime lastUsed = last instanceof Timestamp ts ? ts.toLocalDateTime() : (LocalDateTime) last;
            result.add(new ToolUsage((String) row[0], lastUsed, ((Number) row[2]).longValue(),
                    ((Number) row[3]).longValue(), ((Number) row[4]).longValue(), ((Number) row[5]).longValue()));
        }
        return result;
    }
}
