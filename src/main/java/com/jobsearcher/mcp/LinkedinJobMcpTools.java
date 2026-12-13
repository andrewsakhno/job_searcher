package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.service.ChatControlBridgeService;
import com.jobsearcher.service.LinkedinJobIngestionService;
import com.jobsearcher.service.LinkedinRateLimiter;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * MCP tools that search/read LinkedIn jobs through the candidate's own logged-in Chrome session (the
 * chat-control command bridge), since server-side Jsoup calls hit LinkedIn's authwall. Kept out of
 * {@link ExtensionMcpConfig} like {@link ExternalLlmMcpTools}.
 */
@Component
public class LinkedinJobMcpTools {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    /** Extension picks commands up on a ~30s poll, then loads a page and lazy-scrolls it. */
    private static final long JOB_COMMAND_TIMEOUT_SECONDS = 100;
    private static final String GLOBAL_COMMAND_THREAD_ID = "GLOBAL";
    private static final int DEFAULT_LIMIT = 25;
    private static final int MAX_LIMIT = 100;

    private static final String CMD_SEARCH = "SEARCH_LINKEDIN_JOBS";
    private static final String CMD_DETAILS = "GET_LINKEDIN_JOB_DETAILS";

    private final ChatControlBridgeService bridge;
    private final LinkedinJobIngestionService ingestion;

    private final LinkedinRateLimiter rateLimiter;

    private final LinkedinPostMcpTools postTools;

    private final LinkedinPeopleMcpTools peopleTools;

    public LinkedinJobMcpTools(ChatControlBridgeService bridge, LinkedinJobIngestionService ingestion,
                               LinkedinRateLimiter rateLimiter, LinkedinPostMcpTools postTools,
                               LinkedinPeopleMcpTools peopleTools) {
        this.bridge = bridge;
        this.ingestion = ingestion;
        this.rateLimiter = rateLimiter;
        this.postTools = postTools;
        this.peopleTools = peopleTools;
    }

    /** Job tools plus the LinkedIn post tools, which share the same Chrome-bridge guard (see {@link LinkedinPostMcpTools}). */
    public List<McpServerFeatures.SyncToolSpecification> all() {
        List<McpServerFeatures.SyncToolSpecification> tools = new ArrayList<>(List.of(searchTool(), detailsTool(), importTool()));
        tools.addAll(postTools.all());
        tools.addAll(peopleTools.all());
        return tools;
    }

    private McpServerFeatures.SyncToolSpecification searchTool() {
        return spec("linkedin_search_jobs",
                "Searches LinkedIn Jobs through the candidate's logged-in Chrome tab and returns the job cards "
                        + "{jobId, title, company, companyUrl, location, workplaceType, postedTimeAgo, isEasyApply, url}. "
                        + "With saveToDb=true each card is upserted into job_postings (source 'LinkedIn', jobId 'linkedin-<id>') "
                        + "and a 'persistence' entry is added per job. Cards carry no description - call "
                        + "linkedin_get_job_details / linkedin_import_job for that. Requires Chrome running with the extension.",
                Map.of("keywords", Map.of("type", "string", "description", "Search query, e.g. 'Senior Java Developer'"),
                        "location", Map.of("type", "string", "description", "e.g. 'Poland', 'Krakow'"),
                        "remoteOnly", Map.of("type", "boolean", "description", "Only 100% remote positions"),
                        "postedWithin", Map.of("type", "string", "enum", List.of("24h", "week", "month", "any")),
                        "limit", Map.of("type", "integer", "description", "Max jobs to scrape, default 25, max 100"),
                        "saveToDb", Map.of("type", "boolean", "description", "Upsert discovered jobs into job_postings, default false")),
                List.of("keywords"),
                args -> {
                    String keywords = str(args, "keywords");
                    if (keywords == null) throw new IllegalArgumentException("keywords is required");
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("keywords", keywords);
                    payload.put("location", str(args, "location"));
                    payload.put("remoteOnly", bool(args, "remoteOnly", false));
                    payload.put("postedWithin", str(args, "postedWithin"));
                    payload.put("maxResults", clampLimit(args.get("limit")));
                    Map<String, Object> result = dispatch(CMD_SEARCH, payload);

                    List<?> jobs = result.get("jobs") instanceof List<?> l ? l : List.of();
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("count", jobs.size());
                    out.put("jobs", jobs);
                    if (bool(args, "saveToDb", false)) {
                        List<Map<String, Object>> persistence = new ArrayList<>();
                        for (Object job : jobs) {
                            if (job instanceof Map<?, ?> m) {
                                @SuppressWarnings("unchecked")
                                Map<String, Object> card = (Map<String, Object>) m;
                                persistence.add(ingestion.upsertSearchResult(card));
                            }
                        }
                        out.put("persistence", persistence);
                    }
                    return out;
                });
    }

    private McpServerFeatures.SyncToolSpecification detailsTool() {
        return spec("linkedin_get_job_details",
                "Opens one LinkedIn job in the candidate's Chrome and scrapes the full description, criteria "
                        + "(seniority, employment type, function, industries), applicant count, Easy Apply flag and the "
                        + "hirer/recruiter contact when shown (recruiter {name, title, profileUrl}). With saveToDb=true the "
                        + "description/recruiter are persisted into job_postings (the posting is created if unknown).",
                Map.of("jobId", Map.of("type", "string", "description", "Numeric id, 'linkedin-<id>' or a LinkedIn job URL"),
                        "saveToDb", Map.of("type", "boolean", "description", "default false")),
                List.of("jobId"),
                args -> fetchDetails(requireNumericId(args, "jobId"), bool(args, "saveToDb", false)));
    }

    private McpServerFeatures.SyncToolSpecification importTool() {
        return spec("linkedin_import_job",
                "Fetches a LinkedIn job's details through Chrome and saves it into job_postings in one step. "
                        + "Returns {id, jobId, status, ...} for the created/updated row. recommended=true also flags it "
                        + "'recommended' for CV tailoring.",
                Map.of("jobIdOrUrl", Map.of("type", "string"),
                        "recommended", Map.of("type", "boolean", "description", "default false")),
                List.of("jobIdOrUrl"),
                args -> {
                    String numericId = requireNumericId(args, "jobIdOrUrl");
                    Map<String, Object> out = fetchDetails(numericId, true);
                    @SuppressWarnings("unchecked")
                    Map<String, Object> persistence = (Map<String, Object>) out.get("persistence");
                    if (bool(args, "recommended", false) && persistence != null && Boolean.TRUE.equals(persistence.get("saved"))) {
                        ingestion.setRecommended(numericId, true);
                        out.put("recommended", true);
                    }
                    return out;
                });
    }

    private Map<String, Object> fetchDetails(String numericId, boolean save) throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("jobId", numericId);
        Map<String, Object> result = dispatch(CMD_DETAILS, payload);
        @SuppressWarnings("unchecked")
        Map<String, Object> details = result.get("details") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jobId", LinkedinJobIngestionService.JOB_ID_PREFIX + numericId);
        out.put("url", ingestion.canonicalUrl(numericId));
        out.put("details", details);
        if (save) {
            out.put("persistence", details.isEmpty()
                    ? Map.<String, Object>of("saved", false, "reason", "nothing scraped (job removed, or login/captcha wall?)")
                    : ingestion.upsertDetails(numericId, details));
        }
        return out;
    }

    /** Dispatches a command to the extension and blocks for its result; extension-side errors surface as exceptions. */
    private Map<String, Object> dispatch(String type, Map<String, Object> payload) throws Exception {
        // Every LinkedIn page action driven from MCP passes the limiter first - no path around it.
        rateLimiter.acquire();
        try {
            Map<String, Object> result = bridge.dispatchAndWait(type, GLOBAL_COMMAND_THREAD_ID, payload, JOB_COMMAND_TIMEOUT_SECONDS).get();
            if (result.get("error") != null) throw new IllegalStateException(String.valueOf(result.get("error")));
            return result;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof TimeoutException) {
                throw new IllegalStateException("No response from the extension within " + JOB_COMMAND_TIMEOUT_SECONDS
                        + "s. Is Chrome running with the extension and its side panel open?");
            }
            throw new IllegalStateException("Failed: " + e.getCause(), e.getCause());
        }
    }

    private String requireNumericId(Map<String, Object> args, String key) {
        return ingestion.extractNumericId(str(args, key))
                .orElseThrow(() -> new IllegalArgumentException(key + " must be a LinkedIn job id, 'linkedin-<id>' or job URL"));
    }

    private static int clampLimit(Object raw) {
        int limit = raw instanceof Number n ? n.intValue() : DEFAULT_LIMIT;
        return Math.max(1, Math.min(limit, MAX_LIMIT));
    }

    private static String str(Map<String, Object> args, String key) {
        return args.get(key) instanceof String s && !s.isBlank() ? s.trim() : null;
    }

    private static boolean bool(Map<String, Object> args, String key, boolean fallback) {
        return args.get(key) instanceof Boolean b ? b : fallback;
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
