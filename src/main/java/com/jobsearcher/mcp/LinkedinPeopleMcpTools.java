package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.service.ChatControlBridgeService;
import com.jobsearcher.service.LinkedinRateLimiter;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * MCP tools that find LinkedIn people, read a profile's contact info and send connection requests through
 * the candidate's logged-in Chrome (the chat-control command bridge). Mirrors {@link LinkedinPostMcpTools}.
 */
@Component
public class LinkedinPeopleMcpTools {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final long COMMAND_TIMEOUT_SECONDS = 150;
    private static final String GLOBAL_COMMAND_THREAD_ID = "GLOBAL";
    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 30;
    static final int MAX_NOTE_CHARS = 300;
    private static final Pattern PROFILE_URL = Pattern.compile("^https://([a-z]{2,3}\\.)?linkedin\\.com/in/[^/?#\\s]+/?.*$", Pattern.CASE_INSENSITIVE);

    private static final String CMD_SEARCH = "SEARCH_LINKEDIN_PEOPLE";
    private static final String CMD_CONTACT = "GET_LINKEDIN_PROFILE_CONTACT";
    private static final String CMD_CONNECT = "SEND_LINKEDIN_CONNECTION_REQUEST";
    private static final String ARG_PROFILE_URL = "profileUrl";

    private final ChatControlBridgeService bridge;
    private final LinkedinRateLimiter rateLimiter;

    public LinkedinPeopleMcpTools(ChatControlBridgeService bridge, LinkedinRateLimiter rateLimiter) {
        this.bridge = bridge;
        this.rateLimiter = rateLimiter;
    }

    public List<McpServerFeatures.SyncToolSpecification> all() {
        return List.of(searchTool(), contactTool(), connectTool());
    }

    private McpServerFeatures.SyncToolSpecification searchTool() {
        return spec("linkedin_search_people",
                "Searches LinkedIn people through the candidate's logged-in Chrome tab and returns "
                        + "{name, headline, location, profileUrl, connectionDegree} per result (connectionDegree 1st/2nd/3rd, "
                        + "null when LinkedIn hides it). `company` narrows results to people mentioning that company. "
                        + "Requires Chrome running with the extension.",
                Map.of("keywords", Map.of("type", "string", "description", "e.g. 'technical recruiter java'"),
                        "company", Map.of("type", "string", "description", "Optional company name, e.g. 'SmartRecruiters'"),
                        "limit", Map.of("type", "integer", "description", "Max people, default 10, max 30")),
                List.of("keywords"),
                args -> {
                    String keywords = str(args, "keywords");
                    if (keywords == null) throw new IllegalArgumentException("keywords is required");
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("keywords", keywords);
                    payload.put("company", str(args, "company"));
                    payload.put("maxResults", clamp(args.get("limit"), DEFAULT_LIMIT, MAX_LIMIT));
                    Map<String, Object> result = dispatch(CMD_SEARCH, payload);
                    List<?> people = result.get("people") instanceof List<?> l ? l : List.of();
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("count", people.size());
                    out.put("people", people);
                    return out;
                });
    }

    private McpServerFeatures.SyncToolSpecification contactTool() {
        return spec("linkedin_get_profile_contact_info",
                "Opens a LinkedIn profile in the candidate's Chrome, reads its Contact info modal and returns "
                        + "{name, connectionDegree, messageAvailability, emails[], phones[], websites[]}. messageAvailability is "
                        + "'1st connection' (direct message possible), 'Open Profile' (message without InMail) or 'InMail required' "
                        + "(heuristic from the visible Message/Connect buttons). Emails are only visible for 1st-degree connections "
                        + "or when the member made them public.",
                Map.of(ARG_PROFILE_URL, Map.of("type", "string", "description", "https://www.linkedin.com/in/<slug>/")),
                List.of(ARG_PROFILE_URL),
                args -> {
                    Map<String, Object> result = dispatch(CMD_CONTACT, Map.of(ARG_PROFILE_URL, requireProfileUrl(args)));
                    return result.getOrDefault("contact", Map.of());
                });
    }

    private McpServerFeatures.SyncToolSpecification connectTool() {
        return spec("linkedin_send_connection_request",
                "Sends a LinkedIn connection request to the profile through the candidate's Chrome, with an optional "
                        + "personal note (max " + MAX_NOTE_CHARS + " characters). Returns {sent, status, noteIncluded}; status is one of "
                        + "sent, already_connected, already_pending, connect_unavailable, note_unavailable, unconfirmed. "
                        + "This acts on the candidate's real account - only call it for a person the candidate asked to contact.",
                Map.of(ARG_PROFILE_URL, Map.of("type", "string", "description", "https://www.linkedin.com/in/<slug>/"),
                        "note", Map.of("type", "string", "description", "Optional note, max " + MAX_NOTE_CHARS + " characters")),
                List.of(ARG_PROFILE_URL),
                args -> {
                    String note = str(args, "note");
                    if (note != null && note.length() > MAX_NOTE_CHARS) {
                        throw new IllegalArgumentException("note is " + note.length() + " characters, max " + MAX_NOTE_CHARS);
                    }
                    Map<String, Object> payload = new HashMap<>();
                    payload.put(ARG_PROFILE_URL, requireProfileUrl(args));
                    payload.put("note", note);
                    return dispatch(CMD_CONNECT, payload).getOrDefault("outcome", Map.of());
                });
    }

    static String requireProfileUrl(Map<String, Object> args) {
        String url = str(args, ARG_PROFILE_URL);
        if (url == null || !PROFILE_URL.matcher(url).matches()) {
            throw new IllegalArgumentException(ARG_PROFILE_URL + " must look like https://www.linkedin.com/in/<slug>/");
        }
        return url;
    }

    private Map<String, Object> dispatch(String type, Map<String, Object> payload) throws Exception {
        rateLimiter.acquire();
        try {
            Map<String, Object> result = bridge.dispatchAndWait(type, GLOBAL_COMMAND_THREAD_ID, payload, COMMAND_TIMEOUT_SECONDS).get();
            if (result.get("error") != null) throw new IllegalStateException(String.valueOf(result.get("error")));
            return result;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof TimeoutException) {
                throw new IllegalStateException("No response from the extension within " + COMMAND_TIMEOUT_SECONDS
                        + "s. Is Chrome running with the extension and its side panel open?");
            }
            throw new IllegalStateException("Failed: " + e.getCause(), e.getCause());
        }
    }

    private static int clamp(Object raw, int fallback, int max) {
        int v = raw instanceof Number n ? n.intValue() : fallback;
        return Math.max(1, Math.min(v, max));
    }

    private static String str(Map<String, Object> args, String key) {
        return args.get(key) instanceof String s && !s.isBlank() ? s.trim() : null;
    }

    @FunctionalInterface
    private interface ToolBody {
        Object run(Map<String, Object> args) throws Exception;
    }

    private McpServerFeatures.SyncToolSpecification spec(String name, String description, Map<String, Object> properties,
                                                         List<String> required, ToolBody body) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    try {
                        return McpSchema.CallToolResult.builder()
                                .addTextContent(MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(body.run(arguments))).build();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
                    } catch (Exception e) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent(e.getMessage() == null ? e.toString() : e.getMessage()).build();
                    }
                })
                .build();
    }
}
