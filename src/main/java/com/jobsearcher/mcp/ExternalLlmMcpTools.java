package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.service.ExternalLlmService;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * MCP tools of the external LLM queue ({@code llm_queue_*}), see {@link ExternalLlmService}. Kept out
 * of {@link ExtensionMcpConfig} so that class only gains one dependency instead of six tool methods.
 */
@Component
public class ExternalLlmMcpTools {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    private final ExternalLlmService service;

    public ExternalLlmMcpTools(ExternalLlmService service) {
        this.service = service;
    }

    public List<McpServerFeatures.SyncToolSpecification> all() {
        return List.of(statusTool(), listTool(), nextTool(), submitTool(), releaseTool(), cancelTool());
    }

    private McpServerFeatures.SyncToolSpecification statusTool() {
        return spec("llm_queue_status",
                "Status of the external LLM queue: mode, eligible request types, whether the built-in provider is "
                        + "available, and request counts per status (PENDING/CLAIMED/APPLYING/DONE/NEEDS_INPUT/"
                        + "REJECTED/ERROR/CANCELLED) and per request type.",
                Map.of(), List.of(), args -> service.status());
    }

    private McpServerFeatures.SyncToolSpecification listTool() {
        return spec("llm_queue_list",
                "Lists recent external LLM requests (metadata only, no prompts), newest first. Optional filters: "
                        + "status, type (e.g. CV_GENERATE), limit (default 20, max 50).",
                Map.of("status", Map.of("type", "string"), "type", Map.of("type", "string"),
                        "limit", Map.of("type", "integer")),
                List.of(),
                args -> service.list(str(args, "status"), str(args, "type"),
                        args.get("limit") instanceof Number n ? n.intValue() : null));
    }

    private McpServerFeatures.SyncToolSpecification nextTool() {
        return spec("llm_queue_next",
                "Claims the oldest PENDING external LLM request (optionally of one type) and returns {id, type, jobId, "
                        + "stepIndex, prompt, expectedFlags}. Answer the prompt, then call llm_queue_submit with the same id. "
                        + "Returns {empty: true} when nothing is pending. A claim not answered within 30 minutes is released.",
                Map.of("type", Map.of("type", "string")), List.of(),
                args -> {
                    Optional<Map<String, Object>> claimed = service.next(str(args, "type"));
                    return claimed.isPresent() ? claimed.get() : Map.of("empty", true);
                });
    }

    private McpServerFeatures.SyncToolSpecification submitTool() {
        return spec("llm_queue_submit",
                "Submits the answer for a claimed request as ONE JSON envelope: {\"flag\": \"DONE\"|\"NEEDS_INPUT\"|"
                        + "\"CANNOT_COMPLETE\"|\"ERROR\", \"data\": <answer the prompt asked for>, \"clarifications\": [...], "
                        + "\"message\": \"...\"}. `result` may be that object or its JSON text. The raw envelope is stored and "
                        + "applied. Returns the request's new status; a multi-call request may return to PENDING with a "
                        + "next step (call llm_queue_next again). A malformed envelope is rejected and can be resubmitted.",
                Map.of("id", Map.of("type", "integer"),
                        "result", Map.of("description", "The JSON envelope, as an object or a JSON string")),
                List.of("id", "result"),
                args -> {
                    if (!(args.get("id") instanceof Number id)) throw new IllegalArgumentException("id is required");
                    Object result = args.get("result");
                    if (result == null) throw new IllegalArgumentException("result is required");
                    String raw = result instanceof String s ? s : MAPPER.writeValueAsString(result);
                    return service.submit(id.longValue(), raw);
                });
    }

    private McpServerFeatures.SyncToolSpecification releaseTool() {
        return spec("llm_queue_release",
                "Returns a CLAIMED request to PENDING (you cannot answer it now).",
                Map.of("id", Map.of("type", "integer")), List.of("id"),
                args -> service.release(requireId(args)));
    }

    private McpServerFeatures.SyncToolSpecification cancelTool() {
        return spec("llm_queue_cancel",
                "Cancels a PENDING or CLAIMED request; whoever was waiting on it sees a failure.",
                Map.of("id", Map.of("type", "integer")), List.of("id"),
                args -> service.cancel(requireId(args)));
    }

    @FunctionalInterface
    private interface ToolBody {
        Object run(Map<String, Object> arguments) throws Exception;
    }

    private McpServerFeatures.SyncToolSpecification spec(String name, String description,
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
                    try {
                        return toResult(body.run(arguments));
                    } catch (Exception e) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent(e.getMessage() == null ? e.toString() : e.getMessage()).build();
                    }
                })
                .build();
    }

    private static Long requireId(Map<String, Object> args) {
        if (args.get("id") instanceof Number n) return n.longValue();
        throw new IllegalArgumentException("id is required");
    }

    private static String str(Map<String, Object> args, String key) {
        return args.get(key) instanceof String s && !s.isBlank() ? s : null;
    }

    private static McpSchema.CallToolResult toResult(Object value) throws Exception {
        return McpSchema.CallToolResult.builder()
                .addTextContent(MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value)).build();
    }
}
