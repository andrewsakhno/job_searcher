package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.LinkedinPostManager;
import com.jobsearcher.model.LinkedinPost;
import com.jobsearcher.service.ChatControlBridgeService;
import com.jobsearcher.service.LinkedinPostScrapeCache;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MCP tools that search/read LinkedIn feed posts through the candidate's logged-in Chrome (the
 * chat-control command bridge) and persist them on explicit request. Search/detail results are only
 * held in {@link LinkedinPostScrapeCache}; nothing reaches the database (or the phone) until the
 * external model calls {@code linkedin_save_posts} or passes {@code save=true} to the details tool.
 */
@Component
public class LinkedinPostMcpTools {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final long COMMAND_TIMEOUT_SECONDS = 150;
    private static final String GLOBAL_COMMAND_THREAD_ID = "GLOBAL";
    private static final int DEFAULT_LIMIT = 15;
    private static final int MAX_LIMIT = 50;
    private static final int DEFAULT_MAX_COMMENTS = 60;
    private static final int MAX_COMMENTS = 300;
    private static final Pattern URN_ID = Pattern.compile("(?:activity|ugcPost|share)[:\\-](\\d{10,})");
    private static final Pattern BARE_ID = Pattern.compile("^\\d{10,}$");

    private static final String CMD_SEARCH = "SEARCH_LINKEDIN_POSTS";
    private static final String CMD_DETAILS = "GET_LINKEDIN_POST_DETAILS";

    private final ChatControlBridgeService bridge;
    private final LinkedinRateLimiter rateLimiter;
    private final LinkedinPostScrapeCache cache;
    private final LinkedinPostManager manager;

    public LinkedinPostMcpTools(ChatControlBridgeService bridge, LinkedinRateLimiter rateLimiter,
                                LinkedinPostScrapeCache cache, LinkedinPostManager manager) {
        this.bridge = bridge;
        this.rateLimiter = rateLimiter;
        this.cache = cache;
        this.manager = manager;
    }

    public List<McpServerFeatures.SyncToolSpecification> all() {
        return List.of(searchTool(), detailsTool(), saveTool());
    }

    private McpServerFeatures.SyncToolSpecification searchTool() {
        return spec("linkedin_search_posts",
                "Searches LinkedIn feed posts by keywords through the candidate's logged-in Chrome tab and returns "
                        + "the result cards {urn, url, author, authorUrl, authorHeadline, text, postedAtText, reactions, "
                        + "commentsCount}. Nothing is saved: review the cards, then call linkedin_save_posts with the urns "
                        + "worth keeping (they appear on the phone's Posts tab as pills). Comments are NOT part of a card - "
                        + "call linkedin_get_post_details for the comment tree. Requires Chrome running with the extension.",
                Map.of("keywords", Map.of("type", "string", "description", "Search query, e.g. 'java developer hiring Poland'"),
                        "datePosted", Map.of("type", "string", "enum", List.of("24h", "week", "month", "any"), "description", "default any"),
                        "sortBy", Map.of("type", "string", "enum", List.of("latest", "relevance"), "description", "default latest"),
                        "limit", Map.of("type", "integer", "description", "Max posts, default 15, max 50")),
                List.of("keywords"),
                args -> {
                    String keywords = str(args, "keywords");
                    if (keywords == null) throw new IllegalArgumentException("keywords is required");
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("keywords", keywords);
                    payload.put("datePosted", str(args, "datePosted"));
                    payload.put("sortBy", str(args, "sortBy"));
                    payload.put("maxResults", clamp(args.get("limit"), DEFAULT_LIMIT, MAX_LIMIT));
                    Map<String, Object> result = dispatch(CMD_SEARCH, payload);

                    List<Map<String, Object>> posts = new ArrayList<>();
                    if (result.get("posts") instanceof List<?> raw) {
                        for (Object o : raw) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> card = o instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
                            if (card == null || card.get("urn") == null) continue;
                            cache.put(card, keywords);
                            posts.add(card);
                        }
                    }
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("count", posts.size());
                    out.put("posts", posts);
                    out.put("hint", "Call linkedin_save_posts({urns:[...]}) to keep posts; nothing is saved yet.");
                    return out;
                });
    }

    private McpServerFeatures.SyncToolSpecification detailsTool() {
        return spec("linkedin_get_post_details",
                "Opens one LinkedIn post in the candidate's Chrome and scrapes the full text, the author "
                        + "{author, authorUrl, authorHeadline}, reaction/comment counts and the comment tree: every comment "
                        + "{id, parentId, author, authorUrl, authorHeadline, text, postedAtText, likes}, replies pointing at "
                        + "their parent through parentId. With save=true the post and its comment tree are persisted "
                        + "(shown on the phone's Posts tab); otherwise it is only cached for a later linkedin_save_posts.",
                Map.of("post", Map.of("type", "string", "description", "Post urn ('urn:li:activity:123...'), numeric activity id or a LinkedIn post URL"),
                        "maxComments", Map.of("type", "integer", "description", "Max comments incl. replies, default 60, max 300"),
                        "save", Map.of("type", "boolean", "description", "Persist the post with its comments, default false")),
                List.of("post"),
                args -> {
                    String urn = requireUrn(args, "post");
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("urn", urn);
                    payload.put("maxComments", clamp(args.get("maxComments"), DEFAULT_MAX_COMMENTS, MAX_COMMENTS));
                    Map<String, Object> result = dispatch(CMD_DETAILS, payload);
                    @SuppressWarnings("unchecked")
                    Map<String, Object> post = result.get("post") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
                    if (post.isEmpty()) throw new IllegalStateException("nothing scraped (post removed, or login/captcha wall?)");
                    Map<String, Object> full = new LinkedHashMap<>(post);
                    full.putIfAbsent("urn", urn);
                    cache.put(full, null);
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("post", full);
                    if (bool(args, "save", false)) {
                        LinkedinPost saved = manager.save(full, cache.get(urn).map(LinkedinPostScrapeCache.Entry::searchKeywords).orElse(null));
                        out.put("persistence", Map.of("saved", true, "id", saved.getId()));
                    }
                    return out;
                });
    }

    private McpServerFeatures.SyncToolSpecification saveTool() {
        return spec("linkedin_save_posts",
                "Persists posts found by linkedin_search_posts / linkedin_get_post_details (referenced by urn, no need to "
                        + "resend the text) so they show up as pills on the phone's Posts tab. A post that was opened with "
                        + "linkedin_get_post_details keeps its comment tree; others are saved without comments. Pass urns, or "
                        + "all=true to save everything from the most recent search.",
                Map.of("urns", Map.of("type", "array", "items", Map.of("type", "string"), "description", "Post urns to save"),
                        "all", Map.of("type", "boolean", "description", "Save every post of the most recent search, default false")),
                List.of(),
                args -> {
                    List<LinkedinPostScrapeCache.Entry> toSave = new ArrayList<>();
                    List<String> missing = new ArrayList<>();
                    if (args.get("urns") instanceof List<?> urns) {
                        for (Object u : urns) {
                            String urn = normalizeUrn(String.valueOf(u));
                            LinkedinPostScrapeCache.Entry found = urn == null ? null : cache.get(urn).orElse(null);
                            if (found != null) toSave.add(found);
                            else missing.add(String.valueOf(u));
                        }
                    }
                    if (bool(args, "all", false)) toSave.addAll(cache.lastSearch());
                    if (toSave.isEmpty() && missing.isEmpty()) throw new IllegalArgumentException("pass urns or all=true");

                    List<Map<String, Object>> saved = new ArrayList<>();
                    for (LinkedinPostScrapeCache.Entry e : toSave) {
                        LinkedinPost p = manager.save(e.post(), e.searchKeywords());
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("urn", e.post().get("urn"));
                        row.put("id", p.getId());
                        row.put("withComments", e.post().get("comments") instanceof List<?>);
                        saved.add(row);
                    }
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("savedCount", saved.size());
                    out.put("saved", saved);
                    if (!missing.isEmpty()) out.put("notInCache", missing);
                    return out;
                });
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

    private String requireUrn(Map<String, Object> args, String key) {
        String urn = normalizeUrn(str(args, key));
        if (urn == null) throw new IllegalArgumentException(key + " must be a post urn, numeric activity id or LinkedIn post URL");
        return urn;
    }

    /** Canonical form is 'urn:li:activity:<id>' - the key the scraper and cache use. */
    static String normalizeUrn(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (BARE_ID.matcher(s).matches()) return "urn:li:activity:" + s;
        Matcher m = URN_ID.matcher(s);
        return m.find() ? "urn:li:activity:" + m.group(1) : null;
    }

    private static int clamp(Object raw, int fallback, int max) {
        int v = raw instanceof Number n ? n.intValue() : fallback;
        return Math.max(1, Math.min(v, max));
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
