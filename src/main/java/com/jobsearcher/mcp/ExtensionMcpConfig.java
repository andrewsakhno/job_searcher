package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.LinkedinChatMessageManager;
import com.jobsearcher.manager.LinkedinManagedContactManager;
import com.jobsearcher.model.LinkedinChatMessage;
import com.jobsearcher.model.LinkedinManagedContact;
import com.jobsearcher.service.ChatControlBridgeService;
import com.jobsearcher.service.ExtensionDebugCommandService;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletSseServerTransportProvider;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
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
 *
 * <p>A second, legacy HTTP+SSE transport ({@link HttpServletSseServerTransportProvider}, deprecated by
 * the SDK but still shipped for backwards compatibility) is registered alongside it at
 * {@code /mcp/sse} + {@code /mcp/message}. Some MCP clients (e.g. the Antigravity IDE) still speak the
 * pre-2025-03-26 transport — they open a bare {@code GET} to establish the SSE stream and expect the
 * server to hand back a session id via an {@code endpoint} event, rather than {@code POST}ing an
 * {@code initialize} request first the way Streamable HTTP requires. Against the Streamable-only
 * endpoint that {@code GET} fails with {@code 400 Session ID required}, and the client spins forever
 * retrying it. Both transports share the same tool set (see {@link #registerTools}) and the same
 * underlying services, so either endpoint exposes identical behavior — clients just pick whichever
 * transport they support.
 */
@Configuration
public class ExtensionMcpConfig {

    private static final String MCP_ENDPOINT = "/mcp";
    private static final String MCP_SSE_ENDPOINT = "/mcp/sse";
    private static final String MCP_MESSAGE_ENDPOINT = "/mcp/message";
    private static final long LINKEDIN_DEBUG_TIMEOUT_SECONDS = 20;
    private static final long CHAT_SEND_TIMEOUT_SECONDS = 30;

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

    @Bean
    public HttpServletSseServerTransportProvider mcpLegacySseTransportProvider() {
        return HttpServletSseServerTransportProvider.builder()
                .sseEndpoint(MCP_SSE_ENDPOINT)
                .messageEndpoint(MCP_MESSAGE_ENDPOINT)
                .build();
    }

    @Bean
    public ServletRegistrationBean<HttpServletSseServerTransportProvider> mcpLegacySseServlet(
            HttpServletSseServerTransportProvider transportProvider) {
        ServletRegistrationBean<HttpServletSseServerTransportProvider> registration =
                new ServletRegistrationBean<>(transportProvider, MCP_SSE_ENDPOINT, MCP_MESSAGE_ENDPOINT);
        registration.setAsyncSupported(true);
        registration.setLoadOnStartup(1);
        return registration;
    }

    private static final int DEFAULT_QUERY_MAX_ROWS = 100;
    private static final int HARD_QUERY_MAX_ROWS = 1000;

    @Bean(destroyMethod = "close")
    public McpSyncServer mcpSyncServer(HttpServletStreamableServerTransportProvider transportProvider,
                                        ExtensionDebugCommandService debugCommandService,
                                        DatabaseAccessService databaseAccessService,
                                        ChatControlBridgeService chatControlBridgeService,
                                        LinkedinManagedContactManager managedContactManager,
                                        LinkedinChatMessageManager chatMessageManager) {
        McpSyncServer server = McpServer.sync(transportProvider)
                .serverInfo("job-searcher", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .build();
        registerTools(server, debugCommandService, databaseAccessService, chatControlBridgeService,
                managedContactManager, chatMessageManager);
        return server;
    }

    /**
     * Same tool set as {@link #mcpSyncServer}, bound to the legacy SSE transport instead — see the
     * class-level javadoc for why this second transport exists.
     */
    @Bean(destroyMethod = "close")
    public McpSyncServer mcpLegacySseSyncServer(HttpServletSseServerTransportProvider legacyTransportProvider,
                                                 ExtensionDebugCommandService debugCommandService,
                                                 DatabaseAccessService databaseAccessService,
                                                 ChatControlBridgeService chatControlBridgeService,
                                                 LinkedinManagedContactManager managedContactManager,
                                                 LinkedinChatMessageManager chatMessageManager) {
        McpSyncServer server = McpServer.sync(legacyTransportProvider)
                .serverInfo("job-searcher", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .build();
        registerTools(server, debugCommandService, databaseAccessService, chatControlBridgeService,
                managedContactManager, chatMessageManager);
        return server;
    }

    private void registerTools(McpSyncServer server,
                                ExtensionDebugCommandService debugCommandService,
                                DatabaseAccessService databaseAccessService,
                                ChatControlBridgeService chatControlBridgeService,
                                LinkedinManagedContactManager managedContactManager,
                                LinkedinChatMessageManager chatMessageManager) {
        server.addTool(linkedinDebugScrapeTool(debugCommandService));
        server.addTool(linkedinDebugActionTool(debugCommandService));
        server.addTool(facebookDebugScrapeTool(debugCommandService));
        server.addTool(databaseQueryTool(databaseAccessService));
        server.addTool(databaseExecuteTool(databaseAccessService));
        server.addTool(chatListConversationsTool(managedContactManager));
        server.addTool(chatReadConversationTool(managedContactManager, chatMessageManager));
        server.addTool(chatSendMessageTool(chatControlBridgeService, managedContactManager, chatMessageManager));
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

    /**
     * Every LinkedIn thread on the managed-contacts list (candidate Start-clicked it, or an external MCP
     * client already touched it via {@link #chatReadConversationTool}/{@link #chatSendMessageTool}) —
     * unlike the debug tools above, this and the two chat tools below never touch the browser: they read
     * straight from the durable {@code linkedin_managed_contacts}/{@code linkedin_chat_messages} tables,
     * so they work whether or not the extension's side panel is currently open.
     */
    private McpServerFeatures.SyncToolSpecification chatListConversationsTool(LinkedinManagedContactManager managedContactManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("chat_list_conversations")
                .description("Lists every LinkedIn conversation thread the extension already knows about (managed contacts — "
                        + "started by the candidate or previously touched by an external MCP client), most recently active "
                        + "first. Returns threadId, contactName, lastMessageAt, whether the candidate's browser is currently "
                        + "sitting on that thread (inService), and whether it's currently under external MCP control "
                        + "(external). Reads straight from the database — no browser tab needs to be open.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    List<Map<String, Object>> views = new ArrayList<>();
                    for (LinkedinManagedContact contact : managedContactManager.findAll()) {
                        Map<String, Object> view = new HashMap<>();
                        view.put("threadId", contact.getThreadId());
                        view.put("contactName", contact.getContactName());
                        view.put("lastMessageAt", contact.getLastMessageAt());
                        view.put("inService", contact.isInService());
                        view.put("external", managedContactManager.isExternal(contact.getThreadId()));
                        views.add(view);
                    }
                    return toResult(views);
                })
                .build();
    }

    /**
     * Full durable transcript for one thread ({@link LinkedinChatMessageManager#findHistory}) — every
     * message either side has sent, plus each "me" row's {@code status} (DRAFT while a locally-generated
     * reply is queued but not yet sent, SEND once it actually went out or was scraped straight off the
     * page). Calling this also marks the thread under external control for a short window (see {@link
     * LinkedinManagedContactManager#markExternalControl}), which suppresses the extension's own
     * LLM-drafting auto-continuation for it — an external client reading a thread's transcript is treated
     * as a signal it may be about to reply, same as the send tool below.
     */
    private McpServerFeatures.SyncToolSpecification chatReadConversationTool(LinkedinManagedContactManager managedContactManager,
                                                                               LinkedinChatMessageManager chatMessageManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("chat_read_conversation")
                .description("Reads the full durable transcript of one LinkedIn conversation thread (oldest first): every "
                        + "message from either side, each 'me' message's send status (DRAFT = a locally-drafted reply not yet "
                        + "sent, SEND = actually sent). Reads straight from the database, so it reflects everything logged so "
                        + "far even if no browser tab is currently open on this thread. Marks the thread as under external "
                        + "control for a short window, pausing the extension's own automatic reply-drafting for it.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "threadId", Map.of("type", "string", "description", "The LinkedIn thread id, as returned by chat_list_conversations")
                ), "required", List.of("threadId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object threadIdArg = arguments.get("threadId");
                    if (!(threadIdArg instanceof String) || ((String) threadIdArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("threadId is required").build();
                    }
                    String threadId = (String) threadIdArg;
                    managedContactManager.markExternalControl(threadId, null, null);
                    List<Map<String, Object>> messages = new ArrayList<>();
                    for (LinkedinChatMessage m : chatMessageManager.findHistory(threadId)) {
                        Map<String, Object> view = new HashMap<>();
                        view.put("sender", m.getSender());
                        view.put("text", m.getText());
                        view.put("status", m.getStatus());
                        view.put("createdAt", m.getCreatedAt());
                        messages.add(view);
                    }
                    Map<String, Object> result = new HashMap<>();
                    result.put("threadId", threadId);
                    result.put("messages", messages);
                    return toResult(result);
                })
                .build();
    }

    /**
     * The one chat tool that actually reaches into the browser: dispatches a durable {@code
     * ChatControlCommand} ({@link ChatControlBridgeService}) that whichever side panel is open picks up
     * over SSE, opens the thread's own LinkedIn messaging tab, types {@code text} into its compose box,
     * and clicks Send — the same real send path a candidate's own "Approve & Send" click uses, so the
     * extension never generates or calls an LLM for this text, it only relays what the external model
     * already decided. Requires a LinkedIn messaging tab with this thread open in Chrome, same requirement
     * {@link #linkedinDebugActionTool} already has for any action that touches the page. On a confirmed
     * send, records the message directly into the durable transcript as already-sent (see {@link
     * LinkedinChatMessageManager#recordSent}) and marks the thread under external control, same as the
     * read tool above.
     */
    private McpServerFeatures.SyncToolSpecification chatSendMessageTool(ChatControlBridgeService chatControlBridgeService,
                                                                          LinkedinManagedContactManager managedContactManager,
                                                                          LinkedinChatMessageManager chatMessageManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("chat_send_message")
                .description("Sends a message into a LinkedIn conversation thread on the candidate's behalf — types it into "
                        + "the compose box and clicks Send, the same real action the extension's own 'Approve & Send' button "
                        + "performs. Never calls an LLM: the caller supplies the exact text to send. Requires the extension's "
                        + "side panel to be open in Chrome with a LinkedIn messaging tab already on this thread "
                        + "(https://www.linkedin.com/messaging/thread/<threadId>/) — this tool cannot open a new tab itself. "
                        + "Marks the thread as under external control, pausing the extension's own automatic reply-drafting "
                        + "for it.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "threadId", Map.of("type", "string", "description", "The LinkedIn thread id, as returned by chat_list_conversations"),
                        "text", Map.of("type", "string", "description", "Exact message text to send")
                ), "required", List.of("threadId", "text"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object threadIdArg = arguments.get("threadId");
                    Object textArg = arguments.get("text");
                    if (!(threadIdArg instanceof String) || ((String) threadIdArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("threadId is required").build();
                    }
                    if (!(textArg instanceof String) || ((String) textArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("text is required").build();
                    }
                    String threadId = (String) threadIdArg;
                    String text = (String) textArg;
                    managedContactManager.markExternalControl(threadId, null, null);
                    CompletableFuture<Map<String, Object>> future = chatControlBridgeService.dispatchAndWait(
                            "SEND_MESSAGE", threadId, Map.of("text", text), CHAT_SEND_TIMEOUT_SECONDS);
                    try {
                        Map<String, Object> result = future.get();
                        boolean sent = Boolean.TRUE.equals(result.get("sent"));
                        if (sent) {
                            chatMessageManager.recordSent(threadId, text);
                            return toResult(Map.of("sent", true));
                        }
                        Map<String, Object> failure = new HashMap<>(result);
                        failure.putIfAbsent("sent", false);
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("Not sent: " + failure).build();
                    } catch (ExecutionException e) {
                        boolean timedOut = e.getCause() instanceof TimeoutException;
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent(timedOut
                                        ? "No response from the extension within " + CHAT_SEND_TIMEOUT_SECONDS
                                                + "s. Is a LinkedIn messaging tab open on this thread, with the side panel open?"
                                        : "Failed: " + e.getCause())
                                .build();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
                    }
                })
                .build();
    }

    private McpSchema.CallToolResult toResult(Object value) {
        try {
            String json = DEBUG_RESULT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
            return McpSchema.CallToolResult.builder().addTextContent(json).build();
        } catch (Exception e) {
            return McpSchema.CallToolResult.builder().isError(true).addTextContent("Serialization failed: " + e.getMessage()).build();
        }
    }

    /**
     * Read-only raw SQL access against this app's own Postgres database, delegated to
     * {@link DatabaseAccessService#query} which rejects anything that isn't a {@code SELECT}/{@code WITH}
     * statement — a client wanting to mutate data must use {@link #databaseExecuteTool} instead, so the
     * two tools' names alone tell an operator (or a future audit of MCP call logs) which kind of
     * statement ran, matching this repo's own "SELECT via query, mutations via execute" convention for
     * how a human operates the separate {@code postgres} MCP server (see {@code CLAUDE.md}).
     */
    private McpServerFeatures.SyncToolSpecification databaseQueryTool(DatabaseAccessService databaseAccessService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("database_query")
                .description("Runs a read-only SQL statement (SELECT/WITH) against this app's own Postgres database and returns "
                        + "the matched rows. Rejects any statement that isn't SELECT/WITH — use database_execute for writes. "
                        + "Row count is capped by maxRows (default " + DEFAULT_QUERY_MAX_ROWS + ", hard max " + HARD_QUERY_MAX_ROWS
                        + ") — add your own LIMIT/ORDER BY in the SQL for predictable results rather than relying on this cap alone.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "sql", Map.of("type", "string", "description", "A single SELECT or WITH statement"),
                        "maxRows", Map.of("type", "integer", "description", "Max rows to return (default "
                                + DEFAULT_QUERY_MAX_ROWS + ", capped at " + HARD_QUERY_MAX_ROWS + ")")
                ), "required", List.of("sql"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object sql = arguments.get("sql");
                    if (!(sql instanceof String) || ((String) sql).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("sql is required").build();
                    }
                    int maxRows = DEFAULT_QUERY_MAX_ROWS;
                    Object maxRowsArg = arguments.get("maxRows");
                    if (maxRowsArg instanceof Number) {
                        maxRows = Math.min(HARD_QUERY_MAX_ROWS, Math.max(1, ((Number) maxRowsArg).intValue()));
                    }
                    try {
                        Object rows = databaseAccessService.query((String) sql, maxRows);
                        String json = DEBUG_RESULT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(rows);
                        return McpSchema.CallToolResult.builder().addTextContent(json).build();
                    } catch (IllegalArgumentException e) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent(e.getMessage()).build();
                    } catch (Exception e) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Query failed: " + e.getMessage()).build();
                    }
                })
                .build();
    }

    /**
     * Mutating raw SQL access (INSERT/UPDATE/DELETE/DDL), delegated to {@link DatabaseAccessService#execute}
     * which rejects a {@code SELECT}/{@code WITH} statement — those must go through {@link #databaseQueryTool}.
     */
    private McpServerFeatures.SyncToolSpecification databaseExecuteTool(DatabaseAccessService databaseAccessService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("database_execute")
                .description("Runs a mutating SQL statement (INSERT/UPDATE/DELETE/DDL) against this app's own Postgres database "
                        + "and returns the number of affected rows. Rejects SELECT/WITH statements — use database_query for reads. "
                        + "This writes directly to the live database with no confirmation step of its own — the calling client is "
                        + "responsible for confirming intent with its operator before invoking it, same as any other destructive tool.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "sql", Map.of("type", "string", "description", "A single INSERT/UPDATE/DELETE/DDL statement")
                ), "required", List.of("sql"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object sql = arguments.get("sql");
                    if (!(sql instanceof String) || ((String) sql).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("sql is required").build();
                    }
                    try {
                        int affected = databaseAccessService.execute((String) sql);
                        return McpSchema.CallToolResult.builder().addTextContent("Rows affected: " + affected).build();
                    } catch (IllegalArgumentException e) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent(e.getMessage()).build();
                    } catch (Exception e) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Execute failed: " + e.getMessage()).build();
                    }
                })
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
