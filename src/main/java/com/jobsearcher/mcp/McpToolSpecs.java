package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Shared builder for the "plain JSON in, pretty JSON out" MCP tools kept outside {@link ExtensionMcpConfig}
 * ({@link ExternalLlmMcpTools}, {@link UniversalBrowserMcpTools}): wraps a {@link ToolBody} so any thrown
 * exception becomes an {@code isError} result carrying its message instead of a transport-level failure.
 */
final class McpToolSpecs {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final Logger log = LoggerFactory.getLogger(McpToolSpecs.class);

    private McpToolSpecs() {
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    @FunctionalInterface
    interface ToolBody {
        Object run(Map<String, Object> arguments) throws Exception;
    }

    static McpServerFeatures.SyncToolSpecification spec(String name, String description,
                                                        Map<String, Object> properties, List<String> required,
                                                        ToolBody body) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(Map.of("type", "object", "properties", properties, "required", required,
                        "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    long startNanos = System.nanoTime();
                    try {
                        McpSchema.CallToolResult result = toResult(body.run(arguments));
                        log.info("[MCP-PERF] {}: {}ms", name, elapsedMillis(startNanos));
                        return result;
                    } catch (Exception e) {
                        String message = e.getMessage() == null ? e.toString() : e.getMessage();
                        log.warn("[MCP-PERF] {}: {}ms FAILED: {}", name, elapsedMillis(startNanos), message);
                        return error(message);
                    }
                })
                .build();
    }

    /** A body that already built its own result (e.g. image content) is passed through untouched. */
    static McpSchema.CallToolResult toResult(Object value) throws Exception {
        if (value instanceof McpSchema.CallToolResult ready) return ready;
        return McpSchema.CallToolResult.builder()
                .addTextContent(MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value)).build();
    }

    static McpSchema.CallToolResult error(String message) {
        return McpSchema.CallToolResult.builder().isError(true).addTextContent(message).build();
    }

    static String str(Map<String, Object> args, String key) {
        return args.get(key) instanceof String s && !s.isBlank() ? s : null;
    }

    static boolean bool(Map<String, Object> args, String key, boolean fallback) {
        return args.get(key) instanceof Boolean b ? b : fallback;
    }

    static int integer(Map<String, Object> args, String key, int fallback) {
        return args.get(key) instanceof Number n ? n.intValue() : fallback;
    }

    static String json(Object value) throws Exception {
        return MAPPER.writeValueAsString(value);
    }
}
