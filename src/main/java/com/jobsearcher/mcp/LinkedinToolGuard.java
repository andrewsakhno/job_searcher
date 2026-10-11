package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.mcp.LinkedinActivityCoordinator.Kind;
import com.jobsearcher.service.LinkedinRateLimiter;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Wraps already-built MCP tool specs with the two LinkedIn safeguards without touching the tools
 * themselves: {@link #exclusive} (job work and messaging work never overlap, see
 * {@link LinkedinActivityCoordinator}) and {@link #paced} (the click rate limit, see
 * {@link LinkedinRateLimiter}). Also provides the {@code linkedin_queued_result} tool that reads the
 * outcome of a call the coordinator queued.
 */
@Component
public class LinkedinToolGuard {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final int MAX_LABEL_ARGS_CHARS = 80;

    private final LinkedinActivityCoordinator coordinator;
    private final LinkedinRateLimiter rateLimiter;

    public LinkedinToolGuard(LinkedinActivityCoordinator coordinator, LinkedinRateLimiter rateLimiter) {
        this.coordinator = coordinator;
        this.rateLimiter = rateLimiter;
    }

    /** The tool queues instead of running while the other {@link Kind} is active. */
    public McpServerFeatures.SyncToolSpecification exclusive(Kind kind, McpServerFeatures.SyncToolSpecification spec) {
        return rewrap(spec, (exchange, request) -> coordinator.run(kind, label(spec, request),
                () -> spec.callHandler().apply(exchange, request)));
    }

    /** The tool takes a slot from the LinkedIn click rate limiter before running; a too-long wait is returned as an error. */
    public McpServerFeatures.SyncToolSpecification paced(McpServerFeatures.SyncToolSpecification spec) {
        return rewrap(spec, (exchange, request) -> {
            try {
                rateLimiter.acquire();
            } catch (IllegalStateException e) {
                return McpSchema.CallToolResult.builder().isError(true).addTextContent(e.getMessage()).build();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
            }
            return spec.callHandler().apply(exchange, request);
        });
    }

    public McpServerFeatures.SyncToolSpecification queuedResultTool() {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("linkedin_queued_result")
                .description("Returns the status (QUEUED, RUNNING, DONE, ERROR) and, once finished, the result of a LinkedIn command "
                        + "that was queued because the browser was busy with the other kind of LinkedIn work (job search vs. messaging).")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "queueId", Map.of("type", "string", "description", "The queueId from the 'queued' answer")
                ), "required", List.of("queueId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Object id = request.arguments() == null ? null : request.arguments().get("queueId");
                    Map<String, Object> found = id instanceof String s ? coordinator.lookup(s) : null;
                    if (found == null) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Unknown or expired queueId").build();
                    }
                    try {
                        return McpSchema.CallToolResult.builder()
                                .addTextContent(MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(found)).build();
                    } catch (Exception e) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent(e.getMessage()).build();
                    }
                })
                .build();
    }

    private String label(McpServerFeatures.SyncToolSpecification spec, McpSchema.CallToolRequest request) {
        String args = "";
        try {
            args = request.arguments() == null ? "" : MAPPER.writeValueAsString(request.arguments());
        } catch (Exception ignored) {
            // label is best-effort
        }
        if (args.length() > MAX_LABEL_ARGS_CHARS) args = args.substring(0, MAX_LABEL_ARGS_CHARS) + "...";
        return spec.tool().name() + args;
    }

    private McpServerFeatures.SyncToolSpecification rewrap(McpServerFeatures.SyncToolSpecification spec,
                                                           java.util.function.BiFunction<io.modelcontextprotocol.server.McpSyncServerExchange,
                                                                   McpSchema.CallToolRequest, McpSchema.CallToolResult> handler) {
        return McpServerFeatures.SyncToolSpecification.builder().tool(spec.tool()).callHandler(handler).build();
    }
}
