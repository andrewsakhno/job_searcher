package com.jobsearcher.repository;

import com.jobsearcher.model.McpToolCall;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface McpToolCallRepository extends JpaRepository<McpToolCall, Long> {

    /** One row per tool: {@code [name, lastCalledAt, callsSinceWeek, callsSinceMonth, callsSinceYear, totalCalls]}. */
    @Query(value = """
            SELECT tool_name,
                   MAX(called_at),
                   COUNT(*) FILTER (WHERE called_at >= :weekAgo),
                   COUNT(*) FILTER (WHERE called_at >= :monthAgo),
                   COUNT(*) FILTER (WHERE called_at >= :yearAgo),
                   COUNT(*)
            FROM mcp_tool_calls
            GROUP BY tool_name
            ORDER BY MAX(called_at) DESC
            """, nativeQuery = true)
    List<Object[]> aggregate(@Param("weekAgo") LocalDateTime weekAgo,
                             @Param("monthAgo") LocalDateTime monthAgo,
                             @Param("yearAgo") LocalDateTime yearAgo);
}
