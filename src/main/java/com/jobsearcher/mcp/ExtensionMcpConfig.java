package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.service.ExtensionDebugCommandService;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * Exposes an MCP (Model Context Protocol) server on the existing embedded Tomcat, alongside every
 * {@code @RestController} endpoint, at {@code POST/GET /mcp} (Streamable HTTP transport — see
 * {@code .mcp.json}'s {@code job-searcher} entry). This lets an MCP client (Claude Code itself) drive
 * debugging tools that reach into the Chrome extension, rather than only the candidate manually
 * clicking through the side panel. A plain {@code ServletRegistrationBean} wrapping a raw
 * {@link HttpServletStreamableServerTransportProvider} is used instead of pulling in Spring AI's MCP
 * starter — this app's Spring Boot 3.3.5 predates Spring AI 2.0's minimum version, and the SDK's own
 * docs recommend this exact registration for a plain Spring Web app.
 */
@Configuration
public class ExtensionMcpConfig {

    private static final String MCP_ENDPOINT = "/mcp";
    private static final long LINKEDIN_DEBUG_TIMEOUT_SECONDS = 20;

    @Bean
    public HttpServletStreamableServerTransportProvider mcpTransportProvider() {
        return HttpServletStreamableServerTransportProvider.builder()
                .mcpEndpoint(MCP_ENDPOINT)
                .build();
    }

    @Bean
    public ServletRegistrationBean<HttpServletStreamableServerTransportProvider> mcpServlet(
            HttpServletStreamableServerTransportProvider transportProvider) {
        ServletRegistrationBean<HttpServletStreamableServerTransportProvider> registration =
                new ServletRegistrationBean<>(transportProvider, MCP_ENDPOINT);
        registration.setAsyncSupported(true);
        registration.setLoadOnStartup(1);
        return registration;
    }

    @Bean(destroyMethod = "close")
    public McpSyncServer mcpSyncServer(HttpServletStreamableServerTransportProvider transportProvider,
                                        ExtensionDebugCommandService debugCommandService) {
        McpSyncServer server = McpServer.sync(transportProvider)
                .serverInfo("job-searcher", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .build();
        server.addTool(linkedinDebugScrapeTool(debugCommandService));
        server.addTool(linkedinDebugActionTool(debugCommandService));
        server.addTool(facebookDebugScrapeTool(debugCommandService));
        return server;
    }

    /**
     * Asks whichever LinkedIn messaging tab the candidate currently has the side panel open on to
     * re-run {@code content.js#scrapeLinkedInChat} plus extra selector-count/sample diagnostics
     * ({@code content.js}'s {@code DEBUG_SCRAPE_LINKEDIN_CHAT} handler), and returns the raw JSON.
     * Blocks up to {@link #LINKEDIN_DEBUG_TIMEOUT_SECONDS} for the side panel's poll loop
     * ({@code sidepanel.js}) to pick the command up and report back — a timeout almost always means no
     * side panel is currently open and polling.
     */
    private McpServerFeatures.SyncToolSpecification linkedinDebugScrapeTool(ExtensionDebugCommandService debugCommandService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("linkedin_debug_scrape")
                .description("Debugs the Chrome extension's LinkedIn chat scraper (chrome-extension/content.js#scrapeLinkedInChat). "
                        + "Requires the extension's side panel to be open in Chrome on a LinkedIn messaging conversation tab "
                        + "(https://www.linkedin.com/messaging/thread/...) - it asks that tab to re-run the scrape and reports "
                        + "back selector match counts (real LinkedIn class vs. the generic fallback), the parsed messages, and a "
                        + "sample of raw matched elements, so a scraping failure (e.g. 'No messages found') can be diagnosed "
                        + "without needing separate browser automation.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) ->
                        runDebugCommand(debugCommandService, "SCRAPE_LINKEDIN_CHAT_DEBUG", Map.of()))
                .build();
    }

    /**
     * Generic counterpart to {@link #linkedinDebugScrapeTool}: relays an arbitrary {@code content.js}
     * runtime message (any {@code chrome.runtime.onMessage} handler in the file — e.g.
     * {@code SEND_LINKEDIN_REPLY}, {@code INSERT_LINKEDIN_REPLY} with a {@code text} payload field) to
     * whichever tab the side panel currently has active, and returns its raw response. Exists so a
     * live bug (e.g. "drafted but never auto-sent") can be narrowed down by actually invoking the same
     * action the extension itself would take — e.g. calling {@code SEND_LINKEDIN_REPLY} directly and
     * reading back whether it reports {@code sent}, {@code alreadyAnswered}, or neither — without
     * guessing from static code reading alone. Unlike the scrape tool this can mutate the page (click
     * Send, type text) — it only ever acts on whatever tab is already active in the browser, same as
     * every other content.js action in this extension, so the blast radius is exactly what a candidate
     * clicking the same button in the side panel would cause.
     */
    private McpServerFeatures.SyncToolSpecification linkedinDebugActionTool(ExtensionDebugCommandService debugCommandService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("linkedin_debug_action")
                .description("Relays one runtime message to the Chrome extension's content.js on whichever tab the side panel "
                        + "currently has active, and returns its response verbatim — e.g. messageType 'SEND_LINKEDIN_REPLY' "
                        + "(no payload) to click Send on whatever's in the compose box, or 'INSERT_LINKEDIN_REPLY' with "
                        + "payload {\"text\": \"...\"} to type a reply in. Requires the extension's side panel to be open in "
                        + "Chrome. This can perform a real action on the page (click Send, type text) — same effect as the "
                        + "candidate doing it by hand in the side panel, no more.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "messageType", Map.of("type", "string", "description", "content.js runtime message type, e.g. SEND_LINKEDIN_REPLY"),
                        "payload", Map.of("type", "object", "description", "Extra fields merged into the message, e.g. {\"text\": \"...\"}")
                ), "required", java.util.List.of("messageType"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object messageType = arguments.get("messageType");
                    if (!(messageType instanceof String) || ((String) messageType).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("messageType is required").build();
                    }
                    Object payload = arguments.get("payload");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> payloadMap = payload instanceof Map ? (Map<String, Object>) payload : Map.of();
                    return runDebugCommand(debugCommandService, (String) messageType, payloadMap);
                })
                .build();
    }

    /**
     * Asks whichever Facebook tab the candidate currently has the side panel open on to re-run
     * {@code content.js#scrapeFacebookPosts} plus extraction diagnostics ({@code content.js}'s
     * {@code DEBUG_SCRAPE_FACEBOOK_POSTS} handler), and returns the raw JSON — the Facebook counterpart
     * of {@link #linkedinDebugScrapeTool}, since Facebook's selectors are expected to need the same kind
     * of live iteration LinkedIn's did. Relayed through the generic message-type bridge (no special
     * case needed in {@code sidepanel.js}'s debug poll loop, unlike the LinkedIn scrape tool).
     */
    private McpServerFeatures.SyncToolSpecification facebookDebugScrapeTool(ExtensionDebugCommandService debugCommandService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("facebook_debug_scrape")
                .description("Debugs the Chrome extension's Facebook group post scraper (chrome-extension/content.js#scrapeFacebookPosts). "
                        + "Requires the extension's side panel to be open in Chrome on a Facebook tab (a single group's feed, or the "
                        + "aggregated groups feed at facebook.com/groups/feed/) - it asks that tab to re-run the scrape and reports back "
                        + "the raw [role=article] post count, a per-post extraction sample (including any extraction errors), and the "
                        + "parsed posts, so a scraping gap can be diagnosed without needing separate browser automation.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) ->
                        runDebugCommand(debugCommandService, "DEBUG_SCRAPE_FACEBOOK_POSTS", Map.of()))
                .build();
    }

    private static final ObjectMapper DEBUG_RESULT_MAPPER = new ObjectMapper();

    /** Shared enqueue/wait/format logic for both debug tools above. */
    private McpSchema.CallToolResult runDebugCommand(ExtensionDebugCommandService debugCommandService, String type, Map<String, Object> payload) {
        try {
            Map<String, Object> result = debugCommandService.enqueueAndWait(type, payload, LINKEDIN_DEBUG_TIMEOUT_SECONDS).get();
            String json = DEBUG_RESULT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(result);
            return McpSchema.CallToolResult.builder().addTextContent(json).build();
        } catch (ExecutionException e) {
            boolean timedOut = e.getCause() instanceof TimeoutException;
            return McpSchema.CallToolResult.builder()
                    .isError(true)
                    .addTextContent(timedOut
                            ? "No response from the extension within " + LINKEDIN_DEBUG_TIMEOUT_SECONDS
                                    + "s. Is the side panel open in Chrome on a LinkedIn messaging conversation tab?"
                            : "Failed: " + e.getCause())
                    .build();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
        } catch (Exception e) {
            return McpSchema.CallToolResult.builder().isError(true)
                    .addTextContent("Failed: " + e.getMessage()).build();
        }
    }
}
