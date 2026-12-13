package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.ApplyFlowManager;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.LinkedinChatAttachmentManager;
import com.jobsearcher.manager.LinkedinChatMessageManager;
import com.jobsearcher.manager.LinkedinManagedContactManager;
import com.jobsearcher.model.ApplyFlow;
import com.jobsearcher.model.ApplyFlowStatus;
import com.jobsearcher.model.ApplyFlowStep;
import com.jobsearcher.model.ApplyFlowStepAction;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.LinkedinChatAttachment;
import com.jobsearcher.model.LinkedinChatMessage;
import com.jobsearcher.model.LinkedinManagedContact;
import com.jobsearcher.service.ApplyFlowBridgeService;
import com.jobsearcher.service.AtsPlatformDetector;
import com.jobsearcher.service.ChatControlBridgeService;
import com.jobsearcher.service.CvGenerationService;
import com.jobsearcher.service.ExtensionDataService;
import com.jobsearcher.service.ExtensionDebugCommandService;
import com.jobsearcher.service.LinkedinChatSendService;
import com.jobsearcher.service.RateLimiterService;
import com.jobsearcher.service.VacancyDescriptionRefresher;
import com.jobsearcher.service.VacancyFilterQueryService;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletSseServerTransportProvider;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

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
    /** 45s, not 30 — chat-control commands now navigate/open a tab first when none is already sitting on the right thread/inbox (chrome-extension/sidepanel.js#ensureLinkedinThreadTab/ensureAnyLinkedinMessagingTab), and a full LinkedIn page load + SPA hydration can itself take 10-15s before the actual claim/execute work even starts. */
    private static final long LINKEDIN_SWITCH_TIMEOUT_SECONDS = 100; // chat-control commands are picked up by the extension's 30s alarm poll, then may navigate a tab
    /** Not a real LinkedIn thread id — the {@code chat_control_commands.thread_id} column is {@code NOT NULL}, and these three tools dispatch commands that aren't scoped to one thread (a global mode switch, an inbox-wide scan). */
    private static final String GLOBAL_COMMAND_THREAD_ID = "GLOBAL";
    private static final String INCLUDE_UNANSWERED_ARG = "includeUnanswered"; // MCP arg + LIST_UNREAD payload key, read by background.js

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
    private static final boolean RESOURCES_SUBSCRIBE = false;
    private static final boolean LIST_CHANGED_NOTIFICATIONS = false;

    /**
     * Capabilities shared by both transports. {@code resources} and {@code prompts} are declared (with no
     * resources/prompts registered) on purpose: mcp-core 2.0.0 only registers the
     * {@code resources/list}, {@code resources/templates/list} and {@code prompts/list} handlers when the
     * matching capability is non-null, and for an unregistered method the Streamable HTTP session
     * ({@code McpStreamableServerSession#responseStream}) sends the {@code -32601} error on the per-request
     * SSE stream but never calls {@code transport.closeGracefully()} — so the HTTP response stays open
     * until the client times out. Clients such as Antigravity call those list methods unconditionally
     * right after {@code notifications/initialized} and hang in "initializing". With the capabilities
     * declared, the SDK's built-in handlers answer immediately with empty lists and close the stream.
     */
    static McpSchema.ServerCapabilities serverCapabilities() {
        return McpSchema.ServerCapabilities.builder()
                .tools(true)
                .resources(RESOURCES_SUBSCRIBE, LIST_CHANGED_NOTIFICATIONS)
                .prompts(LIST_CHANGED_NOTIFICATIONS)
                .build();
    }

    @Bean(destroyMethod = "close")
    public McpSyncServer mcpSyncServer(HttpServletStreamableServerTransportProvider transportProvider,
                                        ExtensionDebugCommandService debugCommandService,
                                        DatabaseAccessService databaseAccessService,
                                        ChatControlBridgeService chatControlBridgeService,
                                        LinkedinManagedContactManager managedContactManager,
                                        LinkedinChatMessageManager chatMessageManager,
                                        LinkedinChatAttachmentManager chatAttachmentManager,
                                        LinkedinChatSendService chatSendService,
                                        ApplyFlowBridgeService applyFlowBridgeService,
                                        ApplyFlowManager applyFlowManager,
                                        AtsPlatformDetector atsPlatformDetector,
                                        JobPostingManager jobPostingManager,
                                        ExtensionDataService extensionDataService,
                                        GeneratedCvManager generatedCvManager,
                                        VacancyFilterQueryService vacancyFilterQueryService,
                                        VacancyDescriptionRefresher vacancyDescriptionRefresher,
                                        CvGenerationService cvGenerationService,
                                        RateLimiterService rateLimiterService,
                                        ExternalLlmMcpTools externalLlmMcpTools,
                                        EmailMcpTools emailMcpTools,
                                        LinkedinJobMcpTools linkedinJobMcpTools,
                                        UniversalBrowserMcpTools universalBrowserMcpTools,
                                        LinkedinToolGuard linkedinToolGuard,
                                        McpToolUsageTracker usageTracker) {
        McpSyncServer server = McpServer.sync(transportProvider)
                .serverInfo("job-searcher", "0.1.0")
                .capabilities(serverCapabilities())
                .build();
        registerTools(server, debugCommandService, databaseAccessService, chatControlBridgeService,
                managedContactManager, chatMessageManager, chatAttachmentManager, chatSendService,
                applyFlowBridgeService, applyFlowManager, atsPlatformDetector, jobPostingManager,
                extensionDataService, generatedCvManager, vacancyFilterQueryService,
                vacancyDescriptionRefresher, cvGenerationService, rateLimiterService, externalLlmMcpTools, emailMcpTools, linkedinJobMcpTools, universalBrowserMcpTools, linkedinToolGuard, usageTracker);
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
                                                 LinkedinChatMessageManager chatMessageManager,
                                                 LinkedinChatAttachmentManager chatAttachmentManager,
                                                 LinkedinChatSendService chatSendService,
                                                 ApplyFlowBridgeService applyFlowBridgeService,
                                                 ApplyFlowManager applyFlowManager,
                                                 AtsPlatformDetector atsPlatformDetector,
                                                 JobPostingManager jobPostingManager,
                                                 ExtensionDataService extensionDataService,
                                                 GeneratedCvManager generatedCvManager,
                                                 VacancyFilterQueryService vacancyFilterQueryService,
                                                 VacancyDescriptionRefresher vacancyDescriptionRefresher,
                                                 CvGenerationService cvGenerationService,
                                                 RateLimiterService rateLimiterService,
                                                 ExternalLlmMcpTools externalLlmMcpTools,
                                        EmailMcpTools emailMcpTools,
                                        LinkedinJobMcpTools linkedinJobMcpTools,
                                        UniversalBrowserMcpTools universalBrowserMcpTools,
                                        LinkedinToolGuard linkedinToolGuard,
                                        McpToolUsageTracker usageTracker) {
        McpSyncServer server = McpServer.sync(legacyTransportProvider)
                .serverInfo("job-searcher", "0.1.0")
                .capabilities(serverCapabilities())
                .build();
        registerTools(server, debugCommandService, databaseAccessService, chatControlBridgeService,
                managedContactManager, chatMessageManager, chatAttachmentManager, chatSendService,
                applyFlowBridgeService, applyFlowManager, atsPlatformDetector, jobPostingManager,
                extensionDataService, generatedCvManager, vacancyFilterQueryService,
                vacancyDescriptionRefresher, cvGenerationService, rateLimiterService, externalLlmMcpTools, emailMcpTools, linkedinJobMcpTools, universalBrowserMcpTools, linkedinToolGuard, usageTracker);
        return server;
    }

    /** Registers specs on the real server, recording every call through the usage tracker. */
    private static final class TrackedToolRegistry {
        private final McpSyncServer delegate;
        private final McpToolUsageTracker tracker;

        TrackedToolRegistry(McpSyncServer delegate, McpToolUsageTracker tracker) {
            this.delegate = delegate;
            this.tracker = tracker;
        }

        void addTool(McpServerFeatures.SyncToolSpecification spec) {
            delegate.addTool(tracker.track(spec));
        }
    }

    private void registerTools(McpSyncServer rawServer,
                                ExtensionDebugCommandService debugCommandService,
                                DatabaseAccessService databaseAccessService,
                                ChatControlBridgeService chatControlBridgeService,
                                LinkedinManagedContactManager managedContactManager,
                                LinkedinChatMessageManager chatMessageManager,
                                LinkedinChatAttachmentManager chatAttachmentManager,
                                LinkedinChatSendService chatSendService,
                                ApplyFlowBridgeService applyFlowBridgeService,
                                ApplyFlowManager applyFlowManager,
                                AtsPlatformDetector atsPlatformDetector,
                                JobPostingManager jobPostingManager,
                                ExtensionDataService extensionDataService,
                                GeneratedCvManager generatedCvManager,
                                VacancyFilterQueryService vacancyFilterQueryService,
                                VacancyDescriptionRefresher vacancyDescriptionRefresher,
                                CvGenerationService cvGenerationService,
                                RateLimiterService rateLimiterService,
                                ExternalLlmMcpTools externalLlmMcpTools,
                                        EmailMcpTools emailMcpTools,
                                        LinkedinJobMcpTools linkedinJobMcpTools,
                                        UniversalBrowserMcpTools universalBrowserMcpTools,
                                        LinkedinToolGuard linkedinToolGuard,
                                        McpToolUsageTracker usageTracker) {
        TrackedToolRegistry server = new TrackedToolRegistry(rawServer, usageTracker);
        externalLlmMcpTools.all().forEach(server::addTool);
        emailMcpTools.all().forEach(server::addTool);
        universalBrowserMcpTools.all().forEach(server::addTool);
        linkedinJobMcpTools.all().forEach(t -> server.addTool(linkedinToolGuard.exclusive(LinkedinActivityCoordinator.Kind.JOBS, t)));
        server.addTool(linkedinToolGuard.queuedResultTool());
        server.addTool(linkedinToolGuard.exclusive(LinkedinActivityCoordinator.Kind.MESSAGING, linkedinDebugScrapeTool(debugCommandService)));
        server.addTool(linkedinToolGuard.exclusive(LinkedinActivityCoordinator.Kind.MESSAGING, linkedinToolGuard.paced(linkedinDebugActionTool(debugCommandService))));
        server.addTool(facebookDebugScrapeTool(debugCommandService));
        server.addTool(databaseQueryTool(databaseAccessService));
        server.addTool(databaseExecuteTool(databaseAccessService));
        server.addTool(chatListConversationsTool(managedContactManager, chatMessageManager));
        server.addTool(chatReadConversationTool(managedContactManager, chatMessageManager, chatAttachmentManager));
        server.addTool(linkedinToolGuard.exclusive(LinkedinActivityCoordinator.Kind.MESSAGING, chatSendMessageTool(chatSendService)));
        server.addTool(chatDownloadAttachmentTool(chatAttachmentManager));
        server.addTool(linkedinSetAutoModeTool(chatControlBridgeService));
        server.addTool(linkedinToolGuard.exclusive(LinkedinActivityCoordinator.Kind.MESSAGING, linkedinListUnreadConversationsTool(chatControlBridgeService)));
        server.addTool(linkedinToolGuard.exclusive(LinkedinActivityCoordinator.Kind.MESSAGING, linkedinListConversationsTool(chatControlBridgeService)));
        server.addTool(linkedinToolGuard.exclusive(LinkedinActivityCoordinator.Kind.MESSAGING, linkedinOpenConversationTool(chatControlBridgeService, managedContactManager)));
        server.addTool(applyFlowOpenVacancyTool(applyFlowBridgeService, applyFlowManager, atsPlatformDetector, jobPostingManager, extensionDataService));
        server.addTool(applyFlowReadPageTool(applyFlowBridgeService));
        server.addTool(applyFlowStartRecordingTool(applyFlowManager));
        server.addTool(applyFlowExecuteStepTool(applyFlowBridgeService, applyFlowManager, extensionDataService, generatedCvManager));
        server.addTool(applyFlowFinishRecordingTool(applyFlowManager));
        server.addTool(applyFlowGetTool(applyFlowManager));
        server.addTool(applyFlowListVariantsTool(applyFlowManager));
        server.addTool(applyFlowListBrokenTool(applyFlowManager));
        server.addTool(applyFlowMarkNoFlowTool(applyFlowManager));
        server.addTool(applyFlowExecuteMarkedTool(applyFlowBridgeService, applyFlowManager, atsPlatformDetector, jobPostingManager));
        server.addTool(vacanciesListTool(vacancyFilterQueryService));
        server.addTool(vacancyGetDetailsTool(jobPostingManager, vacancyDescriptionRefresher, generatedCvManager));
        server.addTool(vacanciesFindSimilarTool(vacancyFilterQueryService));
        server.addTool(vacancySetRecommendedTool(jobPostingManager));
        server.addTool(vacancySetImportedTool(jobPostingManager));
        server.addTool(cvAttachToVacancyTool(cvGenerationService));
        server.addTool(cvGenerateForVacancyTool(jobPostingManager, vacancyDescriptionRefresher, cvGenerationService, rateLimiterService));
        server.addTool(cvGetForVacancyTool(generatedCvManager));
    }

    /**
     * Turns "Auto mode" on/off under external control — the one tool that flips both halves of the
     * switch at once: the side panel's own {@code agentMode} radio (so the candidate sees "Auto" selected
     * — the visible/"external" half) AND {@code externalAutoMode}, a persistent flag with no UI control of
     * its own that unconditionally suppresses this app's own LLM-drafting call sites in {@code
     * background.js} (the "internal" half) — see that flag's declaration in {@code background.js} for
     * exactly which mechanisms it gates. Chat history keeps being logged either way; only this app's own
     * reply drafting is what turning this on pauses, since the expectation is the calling MCP client will
     * draft/send replies itself via {@code chat_send_message}. Turning it back off resets {@code agentMode}
     * to {@code manual} (today's safe default) rather than guessing at whatever mode the candidate had
     * selected before — the candidate can always re-pick a mode from the side panel afterward.
     */
    private McpServerFeatures.SyncToolSpecification linkedinSetAutoModeTool(ChatControlBridgeService chatControlBridgeService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("linkedin_set_auto_mode")
                .description("Turns LinkedIn 'Auto mode' on or off under external (MCP) control. When enabled=true: the side "
                        + "panel's Agent-mode radio switches to 'Auto' (visible to the candidate) AND this app's own automatic "
                        + "LLM-drafted replies are unconditionally disabled for every LinkedIn thread — the calling MCP client "
                        + "is expected to read conversations (chat_read_conversation) and send replies itself "
                        + "(chat_send_message) instead. Chat history keeps being logged regardless. When enabled=false: reverts "
                        + "the radio to 'Manual' and re-enables this app's own drafting. Requires the extension's side panel to "
                        + "be open in Chrome.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "enabled", Map.of("type", "boolean", "description", "true to arm external-controlled Auto mode, false to revert to Manual")
                ), "required", List.of("enabled"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object enabledArg = arguments.get("enabled");
                    if (!(enabledArg instanceof Boolean)) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("enabled (boolean) is required").build();
                    }
                    boolean enabled = (Boolean) enabledArg;
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("agentMode", enabled ? "auto" : "manual");
                    payload.put("externalAuto", enabled);
                    CompletableFuture<Map<String, Object>> future = chatControlBridgeService.dispatchAndWait(
                            "SET_MODE", GLOBAL_COMMAND_THREAD_ID, payload, LINKEDIN_SWITCH_TIMEOUT_SECONDS);
                    return awaitChatControlResult(future, LINKEDIN_SWITCH_TIMEOUT_SECONDS);
                })
                .build();
    }

    /**
     * The discovery step for external-controlled Auto mode: asks whichever LinkedIn messaging tab is open
     * to scan its inbox (both the main "Focused" folder and "Message requests", if present) for unread
     * conversations, the same scan {@code background.js#runLinkedinCheck}'s own periodic alarm performs —
     * except this reports every unread item back to the caller instead of silently filtering to only
     * already-managed contacts, since the whole point here is finding threads an external LLM hasn't seen
     * yet. Returns each item's inbox list-item {@code id} (not yet a real thread id — pass it straight
     * into {@link #linkedinOpenConversationTool} to switch to it and learn the real thread id), {@code
     * name}, {@code folder}, and inbox preview {@code snippet}. Never touches the browser beyond reading
     * the inbox list itself — no persona switch happens until {@code linkedin_open_conversation} is
     * called.
     */
    private McpServerFeatures.SyncToolSpecification linkedinListUnreadConversationsTool(ChatControlBridgeService chatControlBridgeService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("linkedin_list_unread_conversations")
                .description("Scans the open LinkedIn messaging inbox (Focused + Message requests folders) for unread "
                        + "conversations and returns them all — not just ones already known to this app. By default also "
                        + "returns read-but-unanswered threads (LinkedIn drops the unread badge as soon as a thread is opened, "
                        + "so a recruiter message the candidate merely looked at would otherwise be lost). Each entry has an "
                        + "'id' (an inbox list-item id, not yet a real thread id), 'name', 'folder', preview 'snippet', "
                        + "'isUnread', 'isLastSenderMe' (preview starts with 'You:'/'You sent…'), and 'needsReply' (the "
                        + "contact had the last word). Pass an entry's id/folder/name into linkedin_open_conversation to "
                        + "switch to it, read its full transcript, and learn its real threadId. Requires the extension's side "
                        + "panel to be open in Chrome — opens the messaging inbox automatically if no LinkedIn messaging tab "
                        + "is open yet.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        INCLUDE_UNANSWERED_ARG, Map.of("type", "boolean", "description",
                                "Also include already-read threads whose last message is from the contact (default true)")
                ), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    boolean includeUnanswered = !Boolean.FALSE.equals(arguments.get(INCLUDE_UNANSWERED_ARG));
                    CompletableFuture<Map<String, Object>> future = chatControlBridgeService.dispatchAndWait(
                            "LIST_UNREAD", GLOBAL_COMMAND_THREAD_ID, Map.of(INCLUDE_UNANSWERED_ARG, includeUnanswered),
                            LINKEDIN_SWITCH_TIMEOUT_SECONDS);
                    return awaitChatControlResult(future, LINKEDIN_SWITCH_TIMEOUT_SECONDS);
                })
                .build();
    }

    /**
     * Full inbox listing (read AND unread), across both folders — the discovery step for a conversation
     * {@link #linkedinListUnreadConversationsTool} can never find because the candidate already read it
     * (so it's not unread) but it was never Start-clicked into the managed list (so {@link
     * #chatListConversationsTool} doesn't know about it either). Otherwise identical shape/contract to the
     * unread-only tool — same inbox list-item {@code id} (not yet a real thread id), pass into
     * {@link #linkedinOpenConversationTool} to switch to it and learn the real threadId.
     */
    private McpServerFeatures.SyncToolSpecification linkedinListConversationsTool(ChatControlBridgeService chatControlBridgeService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("linkedin_list_conversations")
                .description("Scans the open LinkedIn messaging inbox (Focused + Message requests folders) for EVERY "
                        + "conversation, read or unread — use this to find a conversation the candidate has already read "
                        + "(so linkedin_list_unread_conversations won't show it) but that isn't yet known to this app (not "
                        + "returned by chat_list_conversations either, since it was never Start-clicked or previously opened "
                        + "via MCP). Each entry has an 'id' (an inbox list-item id, not yet a real thread id), 'name', "
                        + "'folder', 'snippet', 'isUnread', 'isLastSenderMe', and 'needsReply' (true when the contact, not "
                        + "the candidate, sent the last message per the inbox preview). Pass an entry's id/folder/name into linkedin_open_conversation "
                        + "to switch to it, read its full transcript, and learn its real threadId — this both syncs the "
                        + "conversation into durable history and marks it managed. Requires the extension's side panel to be "
                        + "open in Chrome — opens the messaging inbox automatically if no LinkedIn messaging tab is open yet.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    CompletableFuture<Map<String, Object>> future = chatControlBridgeService.dispatchAndWait(
                            "LIST_ALL", GLOBAL_COMMAND_THREAD_ID, Map.of(), LINKEDIN_SWITCH_TIMEOUT_SECONDS);
                    return awaitChatControlResult(future, LINKEDIN_SWITCH_TIMEOUT_SECONDS);
                })
                .build();
    }

    /**
     * Switches the open LinkedIn messaging tab to one specific conversation ("switches persona", same
     * click-through {@code content.js#openLinkedInThread} every other mechanism in this extension uses)
     * and scrapes its full thread — the browser-driving counterpart to {@link #chatReadConversationTool},
     * which only ever reads what's already durably logged. The freshly scraped transcript is logged into
     * that same durable history and the thread is marked managed (so {@code chat_list_conversations}/
     * {@code chat_read_conversation} can see it immediately, without needing the candidate's own Start
     * click) and under external control, exactly like reading or sending already do.
     */
    private McpServerFeatures.SyncToolSpecification linkedinOpenConversationTool(ChatControlBridgeService chatControlBridgeService,
                                                                                   LinkedinManagedContactManager managedContactManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("linkedin_open_conversation")
                .description("Switches the open LinkedIn messaging tab to one specific conversation (from "
                        + "linkedin_list_unread_conversations, or chat_list_conversations for an already-known thread's own "
                        + "inbox row) and scrapes its full transcript, oldest first. Marks the thread managed and under "
                        + "external control, and logs the transcript into durable history so a later chat_read_conversation "
                        + "call sees it too. Returns {threadId, name, messages} — threadId is what chat_send_message expects. "
                        + "Requires the extension's side panel to be open in Chrome — opens the messaging inbox automatically "
                        + "if no LinkedIn messaging tab is open yet.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "id", Map.of("type", "string", "description", "Inbox list-item id, from linkedin_list_unread_conversations"),
                        "folder", Map.of("type", "string", "description", "'focused' or 'requests', from linkedin_list_unread_conversations (defaults to 'focused')"),
                        "name", Map.of("type", "string", "description", "Contact display name, from linkedin_list_unread_conversations (used to confirm the UI actually switched)")
                ), "required", List.of("id"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object idArg = arguments.get("id");
                    if (!(idArg instanceof String) || ((String) idArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("id is required").build();
                    }
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("id", idArg);
                    payload.put("folder", arguments.get("folder"));
                    payload.put("name", arguments.get("name"));
                    CompletableFuture<Map<String, Object>> future = chatControlBridgeService.dispatchAndWait(
                            "OPEN_CONVERSATION", GLOBAL_COMMAND_THREAD_ID, payload, LINKEDIN_SWITCH_TIMEOUT_SECONDS);
                    try {
                        Map<String, Object> result = future.get();
                        if (result.get("error") != null) {
                            return McpSchema.CallToolResult.builder().isError(true).addTextContent(String.valueOf(result.get("error"))).build();
                        }
                        Object threadId = result.get("threadId");
                        if (threadId instanceof String && !((String) threadId).isBlank()) {
                            managedContactManager.markExternalControl((String) threadId, null, null);
                        }
                        return toResult(result);
                    } catch (ExecutionException e) {
                        return chatControlTimeoutOrFailure(e);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
                    }
                })
                .build();
    }

    /** Shared wait/format logic for the two tools above that don't need to post-process a successful result (unlike linkedin_open_conversation, which also marks external control). */
    private McpSchema.CallToolResult awaitChatControlResult(CompletableFuture<Map<String, Object>> future, long timeoutSeconds) {
        try {
            Map<String, Object> result = future.get();
            if (result.get("error") != null) {
                return McpSchema.CallToolResult.builder().isError(true).addTextContent(String.valueOf(result.get("error"))).build();
            }
            return toResult(result);
        } catch (ExecutionException e) {
            return chatControlTimeoutOrFailure(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
        }
    }

    private McpSchema.CallToolResult chatControlTimeoutOrFailure(ExecutionException e) {
        boolean timedOut = e.getCause() instanceof TimeoutException;
        return McpSchema.CallToolResult.builder().isError(true)
                .addTextContent(timedOut
                        ? "No response from the extension within " + LINKEDIN_SWITCH_TIMEOUT_SECONDS
                                + "s. Is a LinkedIn messaging tab open, with the side panel open?"
                        : "Failed: " + e.getCause())
                .build();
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
    private McpServerFeatures.SyncToolSpecification chatListConversationsTool(LinkedinManagedContactManager managedContactManager,
                                                                                    LinkedinChatMessageManager chatMessageManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("chat_list_conversations")
                .description("Lists every LinkedIn conversation thread the extension already knows about (managed contacts — "
                        + "started by the candidate or previously touched by an external MCP client), most recently active "
                        + "first. Returns threadId, contactName, lastMessageAt, whether the candidate's browser is currently "
                        + "sitting on that thread (inService), and whether it's currently under external MCP control "
                        + "(external). Reads straight from the database — no browser tab needs to be open. "
                        + "Pass unansweredOnly=true to return only threads whose last sent/received message is from the other "
                        + "side ('them') — reliable even after LinkedIn cleared the thread's unread marker; adds "
                        + "lastSender/lastMessageText to each entry.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "unansweredOnly", Map.of("type", "boolean", "description", "Only threads whose last message is from the contact (default false)")
                ), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    boolean unansweredOnly = request.arguments() != null
                            && Boolean.TRUE.equals(request.arguments().get("unansweredOnly"));
                    List<Map<String, Object>> views = new ArrayList<>();
                    for (LinkedinManagedContact contact : managedContactManager.findAll()) {
                        Map<String, Object> view = new HashMap<>();
                        if (unansweredOnly) {
                            var last = chatMessageManager.findLastSentMessage(contact.getThreadId());
                            if (last.isEmpty() || !"them".equals(last.get().getSender())) continue;
                            view.put("lastSender", last.get().getSender());
                            view.put("lastMessageText", last.get().getText());
                            view.put("threadUrl", contact.getThreadUrl());
                        }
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
                                                                               LinkedinChatMessageManager chatMessageManager,
                                                                               LinkedinChatAttachmentManager chatAttachmentManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("chat_read_conversation")
                .description("Reads the full durable transcript of one LinkedIn conversation thread (oldest first): every "
                        + "message from either side with its id and 0-based position (usable as chat_send_message's "
                        + "replyToMessageId/replyToPosition), each 'me' message's send status (DRAFT = a locally-drafted reply not yet "
                        + "sent, SEND = actually sent), and any files shared in that message under 'attachments' (each "
                        + "{id, name, contentType, fileSize} — pass id into chat_download_attachment to get the actual file). "
                        + "Reads straight from the database, so it reflects everything logged so far even if no browser tab is "
                        + "currently open on this thread. Marks the thread as under external control for a short window, "
                        + "pausing the extension's own automatic reply-drafting for it.")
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
                        view.put("id", m.getId());
                        view.put("position", m.getPosition());
                        view.put("sender", m.getSender());
                        view.put("text", m.getText());
                        view.put("status", m.getStatus());
                        view.put("createdAt", m.getCreatedAt());
                        List<Map<String, Object>> attachments = new ArrayList<>();
                        for (LinkedinChatAttachment a : chatAttachmentManager.findByChatMessageId(m.getId())) {
                            attachments.add(Map.of("id", a.getId(), "name", a.getFileName(),
                                    "contentType", a.getContentType() == null ? "" : a.getContentType(), "fileSize", a.getFileSize()));
                        }
                        if (!attachments.isEmpty()) view.put("attachments", attachments);
                        messages.add(view);
                    }
                    Map<String, Object> result = new HashMap<>();
                    result.put("threadId", threadId);
                    result.put("messages", messages);
                    return toResult(result);
                })
                .build();
    }

    /** 15MB — generous for a resume/document but keeps a base64-inlined MCP result from ballooning past what a client comfortably handles; see the tool description for the fallback. */
    private static final long MAX_INLINE_ATTACHMENT_BYTES = 15L * 1024 * 1024;

    /**
     * Returns one attachment's actual file content, base64-inlined directly in the tool result rather
     * than just a URL — an external MCP client may not be able to reach this app's localhost HTTP server
     * the way the extension/webapp UI can, so the bytes travel over the MCP channel itself, same as
     * {@link #chatSendMessageTool} never assumes the caller can reach LinkedIn directly.
     */
    private McpServerFeatures.SyncToolSpecification chatDownloadAttachmentTool(LinkedinChatAttachmentManager chatAttachmentManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("chat_download_attachment")
                .description("Downloads one file attachment from a LinkedIn chat message (see the 'attachments' field on "
                        + "chat_read_conversation's messages). Returns {fileName, contentType, fileSize, dataBase64} with the "
                        + "file's content base64-encoded inline. Files larger than " + (MAX_INLINE_ATTACHMENT_BYTES / (1024 * 1024))
                        + "MB are rejected with a downloadUrl instead (this app's own local HTTP endpoint) for the caller to "
                        + "fetch directly if it can reach localhost.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "attachmentId", Map.of("type", "integer", "description", "Attachment id, from chat_read_conversation's 'attachments' field")
                ), "required", List.of("attachmentId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object idArg = arguments.get("attachmentId");
                    if (!(idArg instanceof Number)) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("attachmentId is required").build();
                    }
                    Long id = ((Number) idArg).longValue();
                    Optional<LinkedinChatAttachment> found = chatAttachmentManager.findById(id);
                    if (found.isEmpty()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("No attachment with id " + id).build();
                    }
                    LinkedinChatAttachment a = found.get();
                    if (a.getFileSize() > MAX_INLINE_ATTACHMENT_BYTES) {
                        return toResult(Map.of("fileName", a.getFileName(), "contentType", a.getContentType() == null ? "" : a.getContentType(),
                                "fileSize", a.getFileSize(), "downloadUrl", "http://localhost:8080/api/extension/linkedin-chat/attachment/" + id + "/download"));
                    }
                    String dataBase64 = java.util.Base64.getEncoder().encodeToString(a.getData());
                    return toResult(Map.of("fileName", a.getFileName(), "contentType", a.getContentType() == null ? "" : a.getContentType(),
                            "fileSize", a.getFileSize(), "dataBase64", dataBase64));
                })
                .build();
    }

    /**
     * The one chat tool that actually reaches into the browser: dispatches a durable chat-control command
     * ({@link ChatControlBridgeService}) that whichever side panel is open picks up over SSE, opens the
     * thread's own LinkedIn messaging tab, types {@code text} into its compose box, attaches any {@code
     * attachments} via LinkedIn's own file inputs, and clicks Send — the same real send path a candidate's
     * own "Approve & Send" click uses, so the extension never generates or calls an LLM for this content,
     * it only relays what the external model already decided. All the actual dispatch/record-keeping is
     * shared with the webapp's own Profile-page composer via {@link LinkedinChatSendService} — see there
     * for exactly what "sent" and per-attachment success mean. Requires a LinkedIn messaging tab with this
     * thread open in Chrome, same requirement {@link #linkedinDebugActionTool} already has for any action
     * that touches the page.
     */
    private McpServerFeatures.SyncToolSpecification chatSendMessageTool(LinkedinChatSendService chatSendService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("chat_send_message")
                .description("Sends a message — text, one or more attachments (images/documents), or both — into a LinkedIn "
                        + "conversation thread on the candidate's behalf: types the text into the compose box, attaches each "
                        + "file via LinkedIn's own attach-a-file/photo controls, and clicks Send, the same real action the "
                        + "extension's own 'Approve & Send' button performs. Never calls an LLM: the caller supplies the exact "
                        + "content to send. Requires the extension's side panel to be open in Chrome — the thread's own tab is "
                        + "opened/navigated to automatically if it isn't already showing (reuses an existing LinkedIn messaging "
                        + "tab if one is open, otherwise opens a new one), so this can take a few extra seconds on the first "
                        + "call for a given thread. Marks the thread as under external control, pausing the extension's "
                        + "own automatic reply-drafting for it. Each attachment must be under "
                        + (LinkedinChatSendService.MAX_ATTACHMENT_BYTES / (1024 * 1024)) + "MB. "
                        + "Optional autoSendDelaySeconds: instead of clicking Send immediately, only types the text into the "
                        + "compose box and lets the extension send it after that many seconds (the candidate sees a countdown "
                        + "and can cancel or edit first). Returns {queued:true, draftId, autoSendDelaySeconds} instead of "
                        + "{sent:true} in that case — the message has NOT been sent yet. Text only, cannot be combined with "
                        + "attachments. Omit it for the normal immediate send. "
                        + "Optional reply parameters make this a native LinkedIn reply quoting one message: give one of "
                        + "replyToMessageId, replyToPosition or replyToLast, optionally with replyToSnippet. If that message "
                        + "cannot be found or quoted on the page, nothing is sent and an error is returned.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "threadId", Map.of("type", "string", "description", "The LinkedIn thread id, as returned by chat_list_conversations"),
                        "text", Map.of("type", "string", "description", "Message text to send. May be omitted/empty if at least one attachment is given."),
                        "autoSendDelaySeconds", Map.of("type", "integer", "description", "Optional. If set (1-" + LinkedinChatSendService.MAX_AUTO_SEND_DELAY_SECONDS
                                + "), insert the text and let the extension auto-send it after this delay instead of sending now. Omit to send immediately."),
                        "replyToMessageId", Map.of("type", "integer", "description", "Optional. Reply to the message with this id, from chat_read_conversation"),
                        "replyToPosition", Map.of("type", "integer", "description", "Optional. Reply to the message at this 0-based position, from chat_read_conversation"),
                        "replyToLast", Map.of("type", "boolean", "description", "Optional, default false. Reply to the other person's latest message shown on the page"),
                        "replyToSnippet", Map.of("type", "string", "description", "Optional. Text the target message must contain on the page; given alone, replies to the latest message containing it"),
                        "attachments", Map.of("type", "array", "description", "Files to attach (images or documents), each under "
                                        + (LinkedinChatSendService.MAX_ATTACHMENT_BYTES / (1024 * 1024)) + "MB",
                                "items", Map.of("type", "object", "properties", Map.of(
                                        "fileName", Map.of("type", "string", "description", "File name including extension, e.g. resume.pdf"),
                                        "contentType", Map.of("type", "string", "description", "MIME type, e.g. application/pdf or image/png"),
                                        "dataBase64", Map.of("type", "string", "description", "Base64-encoded file content")
                                ), "required", List.of("fileName", "dataBase64"), "additionalProperties", false))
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
                    String text = arguments.get("text") instanceof String s ? s : "";
                    List<LinkedinChatSendService.AttachmentInput> attachments = new ArrayList<>();
                    Object attachmentsArg = arguments.get("attachments");
                    if (attachmentsArg instanceof List<?> rawList) {
                        for (Object o : rawList) {
                            if (!(o instanceof Map<?, ?> m)) continue;
                            Object fileName = m.get("fileName");
                            Object dataBase64 = m.get("dataBase64");
                            if (!(fileName instanceof String) || !(dataBase64 instanceof String)) {
                                return McpSchema.CallToolResult.builder().isError(true)
                                        .addTextContent("each attachment needs a string fileName and dataBase64").build();
                            }
                            Object contentType = m.get("contentType");
                            attachments.add(new LinkedinChatSendService.AttachmentInput(
                                    (String) fileName, contentType instanceof String ct ? ct : null, (String) dataBase64));
                        }
                    }
                    if (text.isBlank() && attachments.isEmpty()) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("text or at least one attachment is required").build();
                    }
                    LinkedinChatSendService.ReplyTarget replyTarget = new LinkedinChatSendService.ReplyTarget(
                            arguments.get("replyToMessageId") instanceof Number id ? id.longValue() : null,
                            arguments.get("replyToPosition") instanceof Number position ? position.intValue() : null,
                            Boolean.TRUE.equals(arguments.get("replyToLast")),
                            arguments.get("replyToSnippet") instanceof String snippet ? snippet : null);
                    if (arguments.get("autoSendDelaySeconds") instanceof Number delayArg && delayArg.intValue() != 0) {
                        if (!attachments.isEmpty()) {
                            return McpSchema.CallToolResult.builder().isError(true)
                                    .addTextContent("autoSendDelaySeconds cannot be combined with attachments — omit it to send immediately").build();
                        }
                        LinkedinChatSendService.QueuedOutcome queued = chatSendService.queueForAutoSend(threadId, text, delayArg.intValue(), replyTarget);
                        if (!queued.queued()) {
                            return McpSchema.CallToolResult.builder().isError(true)
                                    .addTextContent("Not queued: " + queued.error()).build();
                        }
                        return toResult(Map.of("sent", false, "queued", true, "draftId", queued.draftId(),
                                "autoSendDelaySeconds", queued.autoSendDelaySeconds()));
                    }
                    LinkedinChatSendService.SendOutcome outcome = chatSendService.send(threadId, text, attachments, replyTarget);
                    if (!outcome.sent()) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("Not sent: " + outcome.error()
                                        + (outcome.attachmentResults().isEmpty() ? "" : ", attachmentResults=" + outcome.attachmentResults()))
                                .build();
                    }
                    return toResult(Map.of("sent", true, "attachmentResults", outcome.attachmentResults()));
                })
                .build();
    }

    private static final long APPLY_FLOW_TIMEOUT_SECONDS = 45;
    /** A REPLAY_FLOW command covers a whole application (open tab, run every recorded step, close tab) and,
     * on a broken step/captcha/unconfirmed submission, background.js now blocks for as long as it takes a
     * human to finish the human-takeover hand-off (see ApplyFlowRun.awaitTakeover) rather than returning
     * immediately — apply_flow_execute_marked must not move on to the next vacancy while this one is still
     * waiting on the candidate. 30 minutes comfortably covers manual form-filling while still bounding a
     * genuinely abandoned tab so the batch call itself can't hang forever. */
    private static final long APPLY_FLOW_REPLAY_TIMEOUT_SECONDS = 1800;

    /**
     * Opens a marked vacancy's URL in a new background tab and starts an {@link ApplyFlowManager}
     * session for it — the entry point for the {@code apply_flow_*} tool family below (recording a new
     * platform's apply flow, or repairing/replaying an existing one). Detects the ATS platform from the
     * tab's own *final* URL host (post-redirect, same reasoning {@code FlowRun} already uses — the
     * vacancy's stored URL and the host the apply form actually lands on can differ), and reports back
     * whether a flow already exists for that platform so the caller knows whether it's recording from
     * scratch or about to repair/replay one.
     */
    private McpServerFeatures.SyncToolSpecification applyFlowOpenVacancyTool(ApplyFlowBridgeService bridgeService,
                                                                               ApplyFlowManager applyFlowManager,
                                                                               AtsPlatformDetector atsPlatformDetector,
                                                                               JobPostingManager jobPostingManager,
                                                                               ExtensionDataService extensionDataService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_open_vacancy")
                .description("Opens a vacancy's URL in a new background browser tab, ready for apply_flow_read_page/"
                        + "execute_step to drive it. Returns {tabId, url, platformKey, domain, existingFlow, dataBlocks} — "
                        + "platformKey is the detected ATS platform (e.g. 'greenhouse') or the raw domain if unrecognized; "
                        + "existingFlow is null if no flow is recorded for this platform yet (record one with "
                        + "apply_flow_start_recording), or {status, stepCount, brokenStepIndex} if one exists (BROKEN means "
                        + "a previous replay failed at brokenStepIndex — resume recording from there to repair it). "
                        + "dataBlocks are this vacancy's available fill values ({key, label, value, group}), the same set "
                        + "the side panel itself uses — pass a block's key as execute_step's dataKey to fill it. Requires the "
                        + "extension's side panel to be open in Chrome.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "jobId", Map.of("type", "string", "description", "The vacancy's jobId, e.g. from database_query against job_postings")
                ), "required", List.of("jobId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object jobIdArg = arguments.get("jobId");
                    if (!(jobIdArg instanceof String) || ((String) jobIdArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("jobId is required").build();
                    }
                    String jobId = (String) jobIdArg;
                    JobPosting job = jobPostingManager.findByJobId(jobId).orElse(null);
                    if (job == null || job.getUrl() == null || job.getUrl().isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("No vacancy with a URL for jobId " + jobId).build();
                    }
                    CompletableFuture<Map<String, Object>> future = bridgeService.dispatchAndWait(
                            "OPEN_VACANCY", null, Map.of("url", job.getUrl()), APPLY_FLOW_TIMEOUT_SECONDS);
                    Map<String, Object> opened;
                    try {
                        opened = future.get();
                    } catch (ExecutionException e) {
                        return applyFlowTimeoutOrFailure(e);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
                    }
                    if (opened.get("error") != null) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent(String.valueOf(opened.get("error"))).build();
                    }
                    Object tabIdRaw = opened.get("tabId");
                    if (!(tabIdRaw instanceof Number)) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Extension did not report a tabId").build();
                    }
                    Long tabId = ((Number) tabIdRaw).longValue();
                    String finalUrl = String.valueOf(opened.getOrDefault("finalUrl", job.getUrl()));
                    String host = hostOf(finalUrl);
                    String platformKey = atsPlatformDetector.resolvePlatformKey(host);
                    applyFlowManager.openSession(tabId, jobId, platformKey, host);
                    Map<String, Object> existingFlowView = applyFlowManager.findByPlatformKey(platformKey)
                            .<Map<String, Object>>map(flow -> Map.of(
                                    "status", flow.getStatus().name(),
                                    "stepCount", applyFlowManager.deserializeSteps(flow.getStepsJson()).size(),
                                    "brokenStepIndex", flow.getBrokenStepIndex() == null ? -1 : flow.getBrokenStepIndex()))
                            .orElse(null);
                    Map<String, Object> result = new HashMap<>();
                    result.put("tabId", tabId);
                    result.put("url", finalUrl);
                    result.put("platformKey", platformKey);
                    result.put("domain", host);
                    result.put("existingFlow", existingFlowView);
                    result.put("dataBlocks", extensionDataService.buildBlocks(jobId));
                    return toResult(result);
                })
                .build();
    }

    private String hostOf(String url) {
        try {
            String host = java.net.URI.create(url).getHost();
            return host == null ? "" : host;
        } catch (Exception e) {
            return "";
        }
    }

    /** Relays {@code AGENT_READ_PAGE} to one specific tab (unlike linkedin_debug_action's "whichever tab is active" relay) — see content.js#readAgentPage. */
    private McpServerFeatures.SyncToolSpecification applyFlowReadPageTool(ApplyFlowBridgeService bridgeService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_read_page")
                .description("Reads the current interactive elements on one specific tab opened via apply_flow_open_vacancy "
                        + "— returns {url, title, elements: [{id, tag, role, text, href, editable}]}. Pass an element's id as "
                        + "targetId into apply_flow_execute_step's action to click/type into it. ids are only valid until the "
                        + "next read of this same tab (the page may have changed).")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "tabId", Map.of("type", "integer", "description", "From apply_flow_open_vacancy's result")
                ), "required", List.of("tabId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Long tabId = requireTabId(request);
                    if (tabId == null) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("tabId is required").build();
                    }
                    CompletableFuture<Map<String, Object>> future = bridgeService.dispatchAndWait("READ_PAGE", tabId, Map.of(), APPLY_FLOW_TIMEOUT_SECONDS);
                    return awaitApplyFlowResult(future);
                })
                .build();
    }

    /**
     * Starts (or restarts) recording on a tab already opened via apply_flow_open_vacancy — every
     * apply_flow_execute_step call on this tab is appended as a step until apply_flow_finish_recording.
     * Pass resumeFromStepIndex to repair a BROKEN flow instead of recording from scratch: the draft is
     * prefilled with the existing flow's own steps up to that index, so finishing only replaces the
     * broken tail.
     */
    private McpServerFeatures.SyncToolSpecification applyFlowStartRecordingTool(ApplyFlowManager applyFlowManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_start_recording")
                .description("Starts recording apply_flow_execute_step calls on this tab as a reusable flow for its ATS "
                        + "platform. Omit resumeFromStepIndex to record a brand-new flow; pass it (from apply_flow_get's "
                        + "brokenStepIndex on a BROKEN flow) to repair one instead — the draft is prefilled with that flow's "
                        + "own steps before the broken one, so apply_flow_finish_recording only replaces the broken tail.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "tabId", Map.of("type", "integer", "description", "From apply_flow_open_vacancy's result"),
                        "resumeFromStepIndex", Map.of("type", "integer", "description", "Optional — repair mode, from a BROKEN flow's brokenStepIndex")
                ), "required", List.of("tabId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Long tabId = requireTabId(request);
                    if (tabId == null) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("tabId is required").build();
                    }
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object resumeArg = arguments.get("resumeFromStepIndex");
                    Integer resumeFrom = resumeArg instanceof Number ? ((Number) resumeArg).intValue() : null;
                    ApplyFlowManager.RecordingSession session = applyFlowManager.startRecording(tabId, resumeFrom);
                    if (session == null) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("No open session for tabId " + tabId + " — call apply_flow_open_vacancy first").build();
                    }
                    return toResult(Map.of("recording", true, "prefilledSteps", session.draftSteps.size()));
                })
                .build();
    }

    /** JS action-type string (content.js#executeAgentAction) -> the enum a recorded ApplyFlowStep stores. Returns null for a type this flow format doesn't persist (e.g. 'scroll' — a reading aid, not a replayable step). */
    private ApplyFlowStepAction stepActionFor(String jsType) {
        if (jsType == null) return null;
        return switch (jsType) {
            case "click" -> ApplyFlowStepAction.CLICK;
            case "type" -> ApplyFlowStepAction.TYPE;
            case "uploadFile" -> ApplyFlowStepAction.UPLOAD_FILE;
            case "navigate" -> ApplyFlowStepAction.NAVIGATE;
            case "wait" -> ApplyFlowStepAction.WAIT;
            default -> null;
        };
    }

    /**
     * Executes one browser action on an already-open tab and, if that tab is currently recording,
     * appends it as a flow step. {@code dataKey} resolves the action's value server-side from this
     * vacancy's own data blocks (or, for {@code "cv.pdf"}, its generated CV PDF) instead of the caller
     * needing to know or carry the actual candidate data — the same "server resolves values, the
     * browser only ever sees the result" split the old Flow auto-apply button already used. Recording a
     * step with a dataKey means every future replay for a different vacancy re-resolves that key fresh,
     * which is the entire point of recording once and reusing across vacancies.
     */
    private McpServerFeatures.SyncToolSpecification applyFlowExecuteStepTool(ApplyFlowBridgeService bridgeService,
                                                                               ApplyFlowManager applyFlowManager,
                                                                               ExtensionDataService extensionDataService,
                                                                               GeneratedCvManager generatedCvManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_execute_step")
                .description("Executes one action against an already-open tab: click/type/navigate/wait against an element "
                        + "(action.targetId from apply_flow_read_page, or action.selector — an XPath) or uploadFile (needs "
                        + "action.selector pointing at a file input). If dataKey is set, the value actually used is resolved "
                        + "server-side from this vacancy's data ('cv.pdf' for the generated CV, or any key from "
                        + "apply_flow_open_vacancy's dataBlocks, e.g. 'cover_letter') instead of action.value — pass "
                        + "staticValue instead for a value that never varies by vacancy (e.g. a fixed dropdown choice). If "
                        + "this tab is currently recording (apply_flow_start_recording), the step is appended to the draft "
                        + "flow automatically. Returns {ok, error?, selector?} — selector is the resolved XPath of the acted-on "
                        + "element, for reference.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "tabId", Map.of("type", "integer", "description", "From apply_flow_open_vacancy's result"),
                        "action", Map.of("type", "object", "description", "{type: 'click'|'type'|'navigate'|'wait'|'uploadFile', targetId?, selector?, value?}",
                                "properties", Map.of(
                                        "type", Map.of("type", "string"),
                                        "targetId", Map.of("type", "string"),
                                        "selector", Map.of("type", "string"),
                                        "value", Map.of("type", "string")
                                ), "required", List.of("type")),
                        "dataKey", Map.of("type", "string", "description", "Optional — resolve action.value from this vacancy's data instead of taking it literally"),
                        "staticValue", Map.of("type", "string", "description", "Optional — a fixed value to record instead of dataKey, for vacancy-independent fields")
                ), "required", List.of("tabId", "action"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Long tabId = requireTabId(request);
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object actionArg = arguments.get("action");
                    if (tabId == null || !(actionArg instanceof Map)) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("tabId and action are required").build();
                    }
                    ApplyFlowManager.RecordingSession session = applyFlowManager.getSession(tabId);
                    if (session == null) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("No open session for tabId " + tabId + " — call apply_flow_open_vacancy first").build();
                    }
                    @SuppressWarnings("unchecked")
                    Map<String, Object> action = new HashMap<>((Map<String, Object>) actionArg);
                    Object dataKeyArg = arguments.get("dataKey");
                    String dataKey = dataKeyArg instanceof String && !((String) dataKeyArg).isBlank() ? (String) dataKeyArg : null;
                    Object staticValueArg = arguments.get("staticValue");
                    String staticValue = staticValueArg instanceof String ? (String) staticValueArg : null;
                    if (dataKey != null) {
                        if ("cv.pdf".equals(dataKey)) {
                            GeneratedCv cv = generatedCvManager.findByJobId(session.jobId).orElse(null);
                            if (cv == null || cv.getPdfBytes() == null || cv.getPdfBytes().length == 0) {
                                return McpSchema.CallToolResult.builder().isError(true)
                                        .addTextContent("No generated CV PDF yet for this vacancy — generate one before recording this step").build();
                            }
                            action.put("type", "uploadFile");
                            Map<String, Object> fileValue = new HashMap<>();
                            fileValue.put("base64", java.util.Base64.getEncoder().encodeToString(cv.getPdfBytes()));
                            fileValue.put("filename", "cv.pdf");
                            fileValue.put("mime", "application/pdf");
                            action.put("value", fileValue);
                        } else {
                            String resolved = extensionDataService.buildBlocks(session.jobId).stream()
                                    .filter(b -> dataKey.equals(b.key()))
                                    .map(ExtensionDataService.DataBlock::value)
                                    .findFirst()
                                    .orElse(null);
                            if (resolved == null) {
                                return McpSchema.CallToolResult.builder().isError(true)
                                        .addTextContent("Unknown dataKey '" + dataKey + "' — check apply_flow_open_vacancy's dataBlocks").build();
                            }
                            action.put("value", resolved);
                        }
                    } else if (staticValue != null) {
                        action.put("value", staticValue);
                    }
                    CompletableFuture<Map<String, Object>> future = bridgeService.dispatchAndWait(
                            "EXECUTE_STEP", tabId, Map.of("action", action), APPLY_FLOW_TIMEOUT_SECONDS);
                    Map<String, Object> result;
                    try {
                        result = future.get();
                    } catch (ExecutionException e) {
                        return applyFlowTimeoutOrFailure(e);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
                    }
                    boolean ok = Boolean.TRUE.equals(result.get("ok"));
                    if (ok && session.recording) {
                        ApplyFlowStepAction stepAction = stepActionFor(String.valueOf(action.get("type")));
                        if (stepAction != null) {
                            String selector = result.get("selector") != null ? String.valueOf(result.get("selector"))
                                    : (action.get("selector") != null ? String.valueOf(action.get("selector")) : null);
                            applyFlowManager.appendStepIfRecording(tabId,
                                    new ApplyFlowStep(stepAction, selector, dataKey, dataKey == null ? staticValue : null));
                        }
                    }
                    return toResult(result);
                })
                .build();
    }

    /** Finishes a recording session started by apply_flow_start_recording, persisting the draft as the platform's new ApplyFlow (upsert) if success and non-empty, discarding it otherwise. Either way the session is removed. */
    private McpServerFeatures.SyncToolSpecification applyFlowFinishRecordingTool(ApplyFlowManager applyFlowManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_finish_recording")
                .description("Finishes recording on this tab. success=true persists the recorded steps as this platform's "
                        + "ApplyFlow (creating it, or replacing the whole flow — including any earlier steps kept from "
                        + "resumeFromStepIndex — if one already existed), ready for background.js's replay engine to reuse "
                        + "on every other marked vacancy on the same platform. success=false discards the draft without "
                        + "touching whatever was already persisted for this platform.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "tabId", Map.of("type", "integer", "description", "From apply_flow_open_vacancy's result"),
                        "success", Map.of("type", "boolean", "description", "true to persist the recorded steps, false to discard them")
                ), "required", List.of("tabId", "success"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Long tabId = requireTabId(request);
                    if (tabId == null) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("tabId is required").build();
                    }
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    boolean success = Boolean.TRUE.equals(arguments.get("success"));
                    // No finalUrl here (unlike the manual-recorder's record/finish) — an MCP-driven recording
                    // session never reports a landing URL back through this tool, so this always resolves to
                    // the platform's default flow, matching this tool's pre-existing behavior.
                    boolean saved = applyFlowManager.finishRecording(tabId, success, null);
                    return toResult(Map.of("saved", saved));
                })
                .build();
    }

    /** Inspects one platform's recorded flow — used before repairing a BROKEN one, or just to see what's there. */
    private McpServerFeatures.SyncToolSpecification applyFlowGetTool(ApplyFlowManager applyFlowManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_get")
                .description("Returns the recorded ApplyFlow for one ATS platform key (from apply_flow_open_vacancy's "
                        + "platformKey): {platformKey, domain, status, version, brokenStepIndex, steps}. Errors if none is "
                        + "recorded yet for this platform.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "platformKey", Map.of("type", "string")
                ), "required", List.of("platformKey"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object platformKeyArg = arguments.get("platformKey");
                    if (!(platformKeyArg instanceof String) || ((String) platformKeyArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("platformKey is required").build();
                    }
                    ApplyFlow flow = applyFlowManager.findByPlatformKey((String) platformKeyArg).orElse(null);
                    if (flow == null) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("No flow recorded yet for platform '" + platformKeyArg + "'").build();
                    }
                    Map<String, Object> view = new HashMap<>();
                    view.put("platformKey", flow.getPlatformKey());
                    view.put("domain", flow.getDomain());
                    view.put("status", flow.getStatus().name());
                    view.put("version", flow.getVersion());
                    view.put("brokenStepIndex", flow.getBrokenStepIndex());
                    view.put("steps", applyFlowManager.deserializeSteps(flow.getStepsJson()));
                    return toResult(view);
                })
                .build();
    }

    /**
     * Lists every additional domain-keyed variant recorded for a platform alongside its default flow —
     * e.g. a platform that sometimes stays on an internal 1-click modal and sometimes redirects to a
     * different ATS domain ends up with one default flow plus one variant per distinct redirect domain
     * (see {@code ApplyFlowManager#finishRecording}'s repair-vs-variant split). Replay always picks
     * whichever one matches the page's actual landing domain on its own — this tool is for visibility
     * into what's been recorded so far, not for choosing which one gets used.
     */
    private McpServerFeatures.SyncToolSpecification applyFlowListVariantsTool(ApplyFlowManager applyFlowManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_list_variants")
                .description("Returns the default ApplyFlow plus every additional domain-keyed ApplyFlowVariant recorded "
                        + "for one ATS platform key: {default: {domain, status, version, brokenStepIndex, stepCount} | null, "
                        + "variants: [{domain, status, version, brokenStepIndex, stepCount}]}. A variant exists when a "
                        + "repair/recording session finished on a different domain than it started on (e.g. an internal "
                        + "1-click modal vs. a redirect to a different external ATS).")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "platformKey", Map.of("type", "string")
                ), "required", List.of("platformKey"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object platformKeyArg = arguments.get("platformKey");
                    if (!(platformKeyArg instanceof String) || ((String) platformKeyArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("platformKey is required").build();
                    }
                    String platformKey = (String) platformKeyArg;
                    Map<String, Object> defaultView = applyFlowManager.findByPlatformKey(platformKey)
                            .<Map<String, Object>>map(flow -> Map.of(
                                    "domain", flow.getDomain(),
                                    "status", flow.getStatus().name(),
                                    "version", flow.getVersion(),
                                    "brokenStepIndex", flow.getBrokenStepIndex() == null ? -1 : flow.getBrokenStepIndex(),
                                    "stepCount", applyFlowManager.deserializeSteps(flow.getStepsJson()).size()))
                            .orElse(null);
                    List<Map<String, Object>> variantViews = applyFlowManager.listVariants(platformKey).stream()
                            .map(v -> {
                                Map<String, Object> view = new HashMap<>();
                                view.put("domain", v.getDomain());
                                view.put("status", v.getStatus().name());
                                view.put("version", v.getVersion());
                                view.put("brokenStepIndex", v.getBrokenStepIndex());
                                view.put("stepCount", applyFlowManager.deserializeSteps(v.getStepsJson()).size());
                                return view;
                            })
                            .toList();
                    Map<String, Object> result = new HashMap<>();
                    result.put("default", defaultView);
                    result.put("variants", variantViews);
                    return toResult(result);
                })
                .build();
    }

    /** Every ApplyFlow currently BROKEN — the batch runner's own worklist for what needs a repair recording session before those marked vacancies can proceed. */
    private McpServerFeatures.SyncToolSpecification applyFlowListBrokenTool(ApplyFlowManager applyFlowManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_list_broken")
                .description("Lists every ApplyFlow whose last replay failed (status BROKEN), oldest-broken first: "
                        + "{platformKey, domain, brokenStepIndex, lastBrokenAt, stepCount}. Pass platformKey into "
                        + "apply_flow_get for the full step list, open a marked vacancy on that platform via "
                        + "apply_flow_open_vacancy, then apply_flow_start_recording(tabId, resumeFromStepIndex=brokenStepIndex) "
                        + "to repair it.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    List<Map<String, Object>> views = applyFlowManager.findBroken().stream()
                            .map(flow -> {
                                Map<String, Object> view = new HashMap<>();
                                view.put("platformKey", flow.getPlatformKey());
                                view.put("domain", flow.getDomain());
                                view.put("brokenStepIndex", flow.getBrokenStepIndex());
                                view.put("lastBrokenAt", flow.getLastBrokenAt());
                                view.put("stepCount", applyFlowManager.deserializeSteps(flow.getStepsJson()).size());
                                return view;
                            })
                            .toList();
                    return toResult(views);
                })
                .build();
    }

    /**
     * Lets an external model give up auto-applying on a marked vacancy's platform: no flow was ever
     * recorded for it, or the recorded/broken one can't be salvaged from this session. Marks that
     * platform's ApplyFlow (creating one if none exists yet) as NO_FLOW so the vacancies page can flag
     * it — its "Record" button turns red — for a human to record from scratch. Closes the session on
     * this tab, same as apply_flow_finish_recording.
     */
    private McpServerFeatures.SyncToolSpecification applyFlowMarkNoFlowTool(ApplyFlowManager applyFlowManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_mark_no_flow")
                .description("Marks this tab's platform as NO_FLOW: use when a marked vacancy's apply form can't be "
                        + "automated from this session (no flow was ever recorded for its platform, or an existing one "
                        + "is broken beyond repair here) — e.g. after apply_flow_open_vacancy/apply_flow_read_page show "
                        + "the form isn't something you can drive. This flags the platform on the vacancies page (its "
                        + "\"Record\" button turns red) so a human records it manually instead. Closes the session on "
                        + "this tab, same as apply_flow_finish_recording(success=false).")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "tabId", Map.of("type", "integer", "description", "From apply_flow_open_vacancy's result")
                ), "required", List.of("tabId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Long tabId = requireTabId(request);
                    if (tabId == null) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("tabId is required").build();
                    }
                    ApplyFlowManager.RecordingSession session = applyFlowManager.getSession(tabId);
                    if (session == null) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("No open session for tabId " + tabId + " — call apply_flow_open_vacancy first").build();
                    }
                    applyFlowManager.markNoFlow(session.platformKey, session.domain);
                    applyFlowManager.closeSession(tabId);
                    return toResult(Map.of("marked", true, "platformKey", session.platformKey));
                })
                .build();
    }

    /**
     * The entry point for 100% external-controlled auto-apply: dispatches one REPLAY_FLOW command per
     * marked vacancy whose ATS platform has an ACTIVE recorded {@link ApplyFlow}, sequentially (one tab
     * at a time — the extension has no way to drive two tabs' worth of form-filling concurrently),
     * skipping anything without a usable flow instead of failing the whole batch. Each dispatch reuses
     * {@link ApplyFlowBridgeService#dispatchAndWait} exactly like every other apply_flow_* tool — the
     * side panel picks up the SSE command, opens the vacancy's tab, runs {@code background.js}'s existing
     * {@code ApplyFlowRun} replay engine against it, and posts the outcome back to {@code
     * POST /api/extension/apply-flow/result/{commandId}}, which is also where the resulting {@code
     * job_postings}/{@code apply_flows} updates happen (see {@code
     * ExtensionApiController#completeApplyFlowCommand}) — this tool only orchestrates, it never touches
     * either table directly.
     */
    private McpServerFeatures.SyncToolSpecification applyFlowExecuteMarkedTool(ApplyFlowBridgeService bridgeService,
                                                                                  ApplyFlowManager applyFlowManager,
                                                                                  AtsPlatformDetector atsPlatformDetector,
                                                                                  JobPostingManager jobPostingManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("apply_flow_execute_marked")
                .description("Auto-applies to every marked vacancy (marked=true) whose ATS platform already has an ACTIVE "
                        + "recorded apply flow — no LLM call, no per-vacancy decision-making, purely a deterministic replay of "
                        + "each platform's recorded step sequence. Runs one vacancy at a time (opens its tab, replays the flow, "
                        + "closes the tab) and, on success, the backend itself sets marked=false/appliedAt=now on that vacancy "
                        + "and bumps the flow's lastUsedAt — no follow-up call needed. A vacancy whose platform has no flow yet, "
                        + "or a BROKEN/NO_FLOW one, is skipped and reported rather than blocking the rest — use "
                        + "apply_flow_list_broken / apply_flow_open_vacancy+apply_flow_start_recording to record or repair one, "
                        + "or apply_flow_mark_no_flow to give up on it. Returns {processed, applied, failed, skipped, results: "
                        + "[{jobId, platformKey, status}]}. Requires the extension's side panel to be open in Chrome.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    int applied = 0;
                    int failed = 0;
                    int skipped = 0;
                    List<Map<String, Object>> results = new ArrayList<>();
                    for (JobPosting job : jobPostingManager.findMarked()) {
                        String jobId = job.getJobId();
                        String url = job.getUrl();
                        if (url == null || url.isBlank()) {
                            skipped++;
                            results.add(Map.of("jobId", jobId, "status", "SKIPPED_NO_URL"));
                            continue;
                        }
                        String host = hostOf(url);
                        String platformKey = atsPlatformDetector.resolvePlatformKey(host);
                        // The vacancy's stored URL may not be where the apply form actually lands (a redirect could put
                        // it on a different domain, matching an ApplyFlowVariant instead of the default flow) — that's
                        // only known once ApplyFlowRun opens the tab, so this just checks *something* is ACTIVE for the
                        // platform and lets the replay itself resolve the exact variant against the true landing domain.
                        if (!applyFlowManager.hasAnyActive(platformKey)) {
                            ApplyFlow flow = applyFlowManager.findByPlatformKey(platformKey).orElse(null);
                            skipped++;
                            String reason = flow == null ? "SKIPPED_NO_FLOW" : "SKIPPED_" + flow.getStatus().name();
                            results.add(Map.of("jobId", jobId, "platformKey", platformKey, "status", reason));
                            continue;
                        }
                        Map<String, Object> payload = Map.of("jobId", jobId, "url", url, "platformKey", platformKey);
                        CompletableFuture<Map<String, Object>> future = bridgeService.dispatchAndWait(
                                "REPLAY_FLOW", null, payload, APPLY_FLOW_REPLAY_TIMEOUT_SECONDS);
                        Map<String, Object> outcome;
                        try {
                            outcome = future.get();
                        } catch (ExecutionException | InterruptedException e) {
                            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                            outcome = Map.of("ok", false, "error", String.valueOf(e.getMessage()));
                        }
                        boolean ok = Boolean.TRUE.equals(outcome.get("ok"));
                        if (ok) applied++; else failed++;
                        results.add(Map.of("jobId", jobId, "platformKey", platformKey,
                                "status", ok ? "APPLIED" : String.valueOf(outcome.getOrDefault("state", "FAILED"))));
                    }
                    Map<String, Object> summary = new HashMap<>();
                    summary.put("processed", applied + failed + skipped);
                    summary.put("applied", applied);
                    summary.put("failed", failed);
                    summary.put("skipped", skipped);
                    summary.put("results", results);
                    return toResult(summary);
                })
                .build();
    }

    private Long requireTabId(McpSchema.CallToolRequest request) {
        Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
        Object tabIdArg = arguments.get("tabId");
        return tabIdArg instanceof Number ? ((Number) tabIdArg).longValue() : null;
    }

    private McpSchema.CallToolResult awaitApplyFlowResult(CompletableFuture<Map<String, Object>> future) {
        try {
            Map<String, Object> result = future.get();
            if (result.get("error") != null) {
                return McpSchema.CallToolResult.builder().isError(true).addTextContent(String.valueOf(result.get("error"))).build();
            }
            return toResult(result);
        } catch (ExecutionException e) {
            return applyFlowTimeoutOrFailure(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
        }
    }

    private McpSchema.CallToolResult applyFlowTimeoutOrFailure(ExecutionException e) {
        boolean timedOut = e.getCause() instanceof TimeoutException;
        return McpSchema.CallToolResult.builder().isError(true)
                .addTextContent(timedOut
                        ? "No response from the extension within " + APPLY_FLOW_TIMEOUT_SECONDS
                                + "s. Is the side panel open in Chrome?"
                        : "Failed: " + e.getCause())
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

    private static final int DESCRIPTION_SHORT_THRESHOLD = 200;
    private static final long CV_GENERATE_WAIT_TIMEOUT_SECONDS = 60;
    private static final long CV_GENERATE_POLL_INTERVAL_MS = 1000;

    /**
     * Vacancies exactly as {@code /vacancies} would show them for the candidate right now (current
     * smart-filters + preferred-match boost order, unless {@code useActiveSmartFilters=false}) — see
     * {@link VacancyFilterQueryService#getFilteredVacancies}.
     */
    private McpServerFeatures.SyncToolSpecification vacanciesListTool(VacancyFilterQueryService vacancyFilterQueryService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("vacancies_list")
                .description("Returns a page of vacancies exactly as the /vacancies page shows them: current smart-filters "
                        + "(company/location/title/skill/source include-exclude lists, the 'hide applied & deleted' toggle, the "
                        + "min vector-score threshold) and the same preferred-match boost sort order, unless "
                        + "useActiveSmartFilters=false (then just keyword, no other filters). Each item has jobId, title, "
                        + "company, locations, source, subSource, salary, url, discoveredAt, marked, appliedAt, dismissed, "
                        + "recommended, imported, cvMatchScore, cvMatchVectorScore, generatedCvStatus (OK/ERROR/NEEDS_INPUT/NONE). Returns "
                        + "{content, page, size, totalElements, totalPages}.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "page", Map.of("type", "integer", "description", "0-based, default 0"),
                        "pageSize", Map.of("type", "integer", "description", "default 20, max 100"),
                        "useActiveSmartFilters", Map.of("type", "boolean", "description", "default true"),
                        "keyword", Map.of("type", "string", "description", "Overrides the persisted title-keyword filter"),
                        "onlyMarked", Map.of("type", "boolean", "description", "Only vacancies with marked=true"),
                        "onlyWithoutCv", Map.of("type", "boolean", "description", "Only vacancies with no generated_cvs row yet"),
                        "minVectorScore", Map.of("type", "integer", "description", "Overrides the persisted min vector-score threshold")
                ), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    int page = intArg(arguments, "page", 0);
                    int pageSize = intArg(arguments, "pageSize", 20);
                    Boolean useActiveSmartFilters = boolArg(arguments, "useActiveSmartFilters");
                    Object keywordArg = arguments.get("keyword");
                    String keyword = keywordArg instanceof String ? (String) keywordArg : null;
                    Boolean onlyMarked = boolArg(arguments, "onlyMarked");
                    Boolean onlyWithoutCv = boolArg(arguments, "onlyWithoutCv");
                    Integer minVectorScore = arguments.get("minVectorScore") instanceof Number n ? n.intValue() : null;

                    var jobPage = vacancyFilterQueryService.getFilteredVacancies(
                            page, pageSize, useActiveSmartFilters, keyword, onlyMarked, onlyWithoutCv, minVectorScore);
                    List<Map<String, Object>> content = jobPage.getContent().stream()
                            .map(this::vacancyViewMap).toList();
                    Map<String, Object> result = new HashMap<>();
                    result.put("content", content);
                    result.put("page", jobPage.getNumber());
                    result.put("size", jobPage.getSize());
                    result.put("totalElements", jobPage.getTotalElements());
                    result.put("totalPages", jobPage.getTotalPages());
                    return toResult(result);
                })
                .build();
    }

    private Map<String, Object> vacancyViewMap(VacancyFilterQueryService.VacancyView v) {
        Map<String, Object> m = new HashMap<>();
        m.put("jobId", v.jobId());
        m.put("title", v.title());
        m.put("company", v.company());
        m.put("locations", v.locations());
        m.put("source", v.source());
        m.put("subSource", v.subSource());
        m.put("salary", v.salary());
        m.put("url", v.url());
        m.put("discoveredAt", v.discoveredAt() == null ? null : v.discoveredAt().toString());
        m.put("marked", v.marked());
        m.put("appliedAt", v.appliedAt() == null ? null : v.appliedAt().toString());
        m.put("dismissed", v.dismissed());
        m.put("recommended", v.recommended());
        m.put("imported", v.imported());
        m.put("cvMatchScore", v.cvMatchScore());
        m.put("cvMatchVectorScore", v.cvMatchVectorScore());
        m.put("generatedCvStatus", v.generatedCvStatus());
        return m;
    }

    private int intArg(Map<String, Object> arguments, String key, int defaultValue) {
        return arguments.get(key) instanceof Number n ? n.intValue() : defaultValue;
    }

    private Boolean boolArg(Map<String, Object> arguments, String key) {
        return arguments.get(key) instanceof Boolean b ? b : null;
    }

    /**
     * Full vacancy record, with an automatic description backfill (see {@link
     * VacancyDescriptionRefresher#ensureDescription}) when the stored description is missing/short —
     * the periodic listing scrape often only carries a card summary, not the full posting text.
     */
    private McpServerFeatures.SyncToolSpecification vacancyGetDetailsTool(JobPostingManager jobPostingManager,
                                                                             VacancyDescriptionRefresher descriptionRefresher,
                                                                             GeneratedCvManager generatedCvManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("vacancy_get_details")
                .description("Returns full details for one vacancy by jobId: title, company, locations, source, subSource, "
                        + "salary, url, description, skills, roles, discoveredAt, marked, appliedAt, dismissed, recommended, imported, cvMatchScore, "
                        + "cvMatchVectorScore, generatedCvStatus. When fetchDescriptionIfMissing=true (default) and the stored "
                        + "description is empty or under " + DESCRIPTION_SHORT_THRESHOLD + " characters (the periodic listing "
                        + "scrape often only has a card summary), fetches the full posting text from its source URL first "
                        + "(VacancyDescriptionRefresher#ensureDescription) and persists it.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "jobId", Map.of("type", "string"),
                        "fetchDescriptionIfMissing", Map.of("type", "boolean", "description", "default true")
                ), "required", List.of("jobId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object jobIdArg = arguments.get("jobId");
                    if (!(jobIdArg instanceof String) || ((String) jobIdArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("jobId is required").build();
                    }
                    String jobId = (String) jobIdArg;
                    JobPosting job = jobPostingManager.findByJobId(jobId).orElse(null);
                    if (job == null) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("No vacancy with jobId " + jobId).build();
                    }
                    boolean fetchIfMissing = !(arguments.get("fetchDescriptionIfMissing") instanceof Boolean b) || b;
                    boolean descriptionShort = job.getDescription() == null || job.getDescription().length() < DESCRIPTION_SHORT_THRESHOLD;
                    if (fetchIfMissing && descriptionShort) {
                        job = descriptionRefresher.ensureDescription(job);
                    }
                    String cvStatus = generatedCvManager.findByJobId(jobId)
                            .map(cv -> cv.getStatus() == null ? "OK" : cv.getStatus())
                            .orElse("NONE");
                    Map<String, Object> view = new HashMap<>();
                    view.put("jobId", job.getJobId());
                    view.put("title", job.getTitle());
                    view.put("company", job.getCompany());
                    view.put("locations", job.getLocations());
                    view.put("source", job.getSource());
                    view.put("subSource", job.getSubSource());
                    view.put("salary", job.getSalary());
                    view.put("url", job.getUrl());
                    view.put("description", job.getDescription());
                    view.put("skills", job.getSkills());
                    view.put("roles", job.getRoles());
                    view.put("discoveredAt", job.getDiscoveredAt() == null ? null : job.getDiscoveredAt().toString());
                    view.put("marked", job.isMarked());
                    view.put("appliedAt", job.getAppliedAt() == null ? null : job.getAppliedAt().toString());
                    view.put("dismissed", job.isDismissed());
                    view.put("recommended", job.isRecommended());
                    view.put("imported", job.isImported());
                    view.put("cvMatchScore", job.getCvMatchScore());
                    view.put("cvMatchVectorScore", job.getCvMatchVectorScore());
                    view.put("generatedCvStatus", cvStatus);
                    return toResult(view);
                })
                .build();
    }

    /**
     * The only way to SET the "recommended" flag — the webapp icon and the Android app can only clear it
     * (see {@code JobApiController#clearRecommended}, {@code SyncService#applyRecommendedClears}).
     */
    private McpServerFeatures.SyncToolSpecification vacancySetRecommendedTool(JobPostingManager jobPostingManager) {
        return vacancyFlagTool(jobPostingManager, "vacancy_set_recommended", "recommended",
                "Flags vacancies as 'recommended' (shown first in the Android app, with an icon in the webapp; the "
                        + "user can only clear the flag, never set it). Takes jobIds (array) and optional recommended "
                        + "(default true; false clears). Returns {updated, notFound}.",
                JobPosting::isRecommended, JobPosting::setRecommended);
    }

    /** The only way to set the display-only "imported" flag; synced one-way to Android (see {@code VacancySyncAdapter}). */
    private McpServerFeatures.SyncToolSpecification vacancySetImportedTool(JobPostingManager jobPostingManager) {
        return vacancyFlagTool(jobPostingManager, "vacancy_set_imported", "imported",
                "Flags vacancies as 'imported' (shown as an icon on the vacancy in the webapp and the Android app). "
                        + "Takes jobIds (array) and optional imported (default true; false clears). Returns {updated, notFound}.",
                JobPosting::isImported, JobPosting::setImported);
    }

    /** Shared handler for MCP tools that set one boolean flag on a batch of vacancies by jobId. */
    private McpServerFeatures.SyncToolSpecification vacancyFlagTool(JobPostingManager jobPostingManager, String toolName,
                                                                     String flagArg, String description,
                                                                     Predicate<JobPosting> getter,
                                                                     BiConsumer<JobPosting, Boolean> setter) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(toolName)
                .description(description)
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "jobIds", Map.of("type", "array", "items", Map.of("type", "string")),
                        flagArg, Map.of("type", "boolean", "description", "default true")
                ), "required", List.of("jobIds"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    if (!(arguments.get("jobIds") instanceof List<?> rawIds) || rawIds.isEmpty()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("jobIds (non-empty array) is required").build();
                    }
                    boolean value = !(arguments.get(flagArg) instanceof Boolean b) || b;
                    List<String> updated = new ArrayList<>();
                    List<String> notFound = new ArrayList<>();
                    for (Object rawId : rawIds) {
                        String jobId = String.valueOf(rawId);
                        JobPosting job = jobPostingManager.findByJobId(jobId).orElse(null);
                        if (job == null) {
                            notFound.add(jobId);
                            continue;
                        }
                        if (getter.test(job) != value) {
                            setter.accept(job, value);
                            job.setLastModifiedAt(LocalDateTime.now());
                            jobPostingManager.save(job);
                        }
                        updated.add(jobId);
                    }
                    return toResult(Map.of("updated", updated, "notFound", notFound));
                })
                .build();
    }

    /** Similar vacancies by title/skills/company — see {@link VacancyFilterQueryService#findSimilar}. */
    private McpServerFeatures.SyncToolSpecification vacanciesFindSimilarTool(VacancyFilterQueryService vacancyFilterQueryService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("vacancies_find_similar")
                .description("Finds vacancies similar to jobId (shared significant title words, overlapping skill tags, or the "
                        + "same company), most recently discovered first. Each candidate has jobId, title, company, "
                        + "discoveredAt, generatedCvStatus, and readyToAttach (true when it already has a fully-rendered OK CV "
                        + "with a PDF — a safe source for cv_attach_to_vacancy).")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "jobId", Map.of("type", "string"),
                        "limit", Map.of("type", "integer", "description", "default 5")
                ), "required", List.of("jobId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object jobIdArg = arguments.get("jobId");
                    if (!(jobIdArg instanceof String) || ((String) jobIdArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("jobId is required").build();
                    }
                    int limit = intArg(arguments, "limit", 5);
                    List<Map<String, Object>> views = vacancyFilterQueryService.findSimilar((String) jobIdArg, limit).stream()
                            .map(sv -> {
                                Map<String, Object> m = new HashMap<>();
                                m.put("jobId", sv.jobId());
                                m.put("title", sv.title());
                                m.put("company", sv.company());
                                m.put("discoveredAt", sv.discoveredAt() == null ? null : sv.discoveredAt().toString());
                                m.put("generatedCvStatus", sv.generatedCvStatus());
                                m.put("readyToAttach", sv.readyToAttach());
                                return m;
                            })
                            .toList();
                    return toResult(views);
                })
                .build();
    }

    /** Attaches (copies or directly stores) a Tailored CV onto a vacancy — see {@link CvGenerationService#attachCv}. */
    private McpServerFeatures.SyncToolSpecification cvAttachToVacancyTool(CvGenerationService cvGenerationService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("cv_attach_to_vacancy")
                .description("Attaches a Tailored CV to targetJobId, no LLM call. Exactly one of sourceJobId (copies an "
                        + "already-generated CV from another vacancy — see vacancies_find_similar's readyToAttach flag), "
                        + "contentJson (a COMPLETE CV document you authored yourself, matching the schema used by "
                        + "cv_get_for_vacancy's contentJson — name, summary >= 50 chars, non-empty skills and experience "
                        + "with bullets are required, partial JSON is rejected) or pdfBase64 (+ filename: a finished PDF "
                        + "stored as-is, no re-render) must be given. For sourceJobId/contentJson the document's vacancy "
                        + "title is patched to targetJobId's own title before its HTML/PDF are rendered and stored. "
                        + "Returns the stored CV's status/contentJson.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "targetJobId", Map.of("type", "string"),
                        "sourceJobId", Map.of("type", "string", "description", "jobId of a vacancy with an existing generated CV to copy"),
                        "contentJson", Map.of("type", "string", "description", "A complete CvDocument JSON string to store directly instead of copying"),
                        "pdfBase64", Map.of("type", "string", "description", "Base64 of a ready PDF to attach as-is"),
                        "filename", Map.of("type", "string", "description", "Required with pdfBase64: reference filename of the PDF"),
                        "name", Map.of("type", "string", "description", "Only used with pdfBase64: candidate name"),
                        "language", Map.of("type", "string", "description", "Only used with contentJson/pdfBase64; default English")
                ), "required", List.of("targetJobId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object targetJobIdArg = arguments.get("targetJobId");
                    if (!(targetJobIdArg instanceof String) || ((String) targetJobIdArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("targetJobId is required").build();
                    }
                    Object sourceJobIdArg = arguments.get("sourceJobId");
                    Object contentJsonArg = arguments.get("contentJson");
                    String sourceJobId = sourceJobIdArg instanceof String s && !s.isBlank() ? s : null;
                    String contentJson = contentJsonArg instanceof String s && !s.isBlank() ? s : null;
                    String pdfBase64 = arguments.get("pdfBase64") instanceof String s && !s.isBlank() ? s : null;
                    if (sourceJobId == null && contentJson == null && pdfBase64 == null) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("One of sourceJobId, contentJson or pdfBase64 is required").build();
                    }
                    Object languageArg = arguments.get("language");
                    String language = languageArg instanceof String s ? s : null;
                    try {
                        GeneratedCv cv = pdfBase64 != null
                                ? cvGenerationService.attachPdf((String) targetJobIdArg,
                                        java.util.Base64.getDecoder().decode(pdfBase64.trim()),
                                        arguments.get("filename") instanceof String f ? f : null,
                                        arguments.get("name") instanceof String n ? n : null, language)
                                : cvGenerationService.attachCv((String) targetJobIdArg, sourceJobId, contentJson, language);
                        return toResult(generatedCvMap(cv));
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent(e.getMessage()).build();
                    } catch (Exception e) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Failed to attach CV: " + e.getMessage()).build();
                    }
                })
                .build();
    }

    private Map<String, Object> generatedCvMap(GeneratedCv cv) {
        Map<String, Object> m = new HashMap<>();
        m.put("jobId", cv.getJobId());
        m.put("language", cv.getLanguage());
        m.put("provider", cv.getProvider());
        m.put("status", cv.getStatus() == null ? "OK" : cv.getStatus());
        m.put("atsWarning", cv.getAtsWarning());
        m.put("pendingClarifications", cv.getPendingClarifications());
        m.put("contentJson", cv.getContentJson());
        m.put("hasPdf", cv.getPdfBytes() != null && cv.getPdfBytes().length > 0);
        return m;
    }

    /**
     * Ensures a description, enqueues generation ({@link CvGenerationService#enqueue}), and either
     * returns the {@code taskId} immediately or (waitForCompletion=true) polls {@link
     * RateLimiterService#pollResult} for up to {@link #CV_GENERATE_WAIT_TIMEOUT_SECONDS}s.
     */
    private McpServerFeatures.SyncToolSpecification cvGenerateForVacancyTool(JobPostingManager jobPostingManager,
                                                                                VacancyDescriptionRefresher descriptionRefresher,
                                                                                CvGenerationService cvGenerationService,
                                                                                RateLimiterService rateLimiterService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("cv_generate_for_vacancy")
                .description("Generates a Tailored CV for jobId via the LLM pipeline. Ensures the vacancy has a full "
                        + "description first (same backfill as vacancy_get_details), then enqueues generation "
                        + "(CvGenerationService#enqueue). With waitForCompletion=false (default) returns {taskId, status: "
                        + "'PENDING'} immediately — poll via cv_get_for_vacancy. With waitForCompletion=true, waits up to "
                        + CV_GENERATE_WAIT_TIMEOUT_SECONDS + "s for completion and returns the finished CV (or {taskId, "
                        + "status:'PENDING'} if it didn't finish in time — check back later with cv_get_for_vacancy). A "
                        + "NEEDS_INPUT outcome means the LLM asked clarifying questions instead of finishing; contentJson is null "
                        + "then and 'clarifications' carries the questions.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "jobId", Map.of("type", "string"),
                        "language", Map.of("type", "string", "description", "default English"),
                        "waitForCompletion", Map.of("type", "boolean", "description", "default false, up to " + CV_GENERATE_WAIT_TIMEOUT_SECONDS + "s")
                ), "required", List.of("jobId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object jobIdArg = arguments.get("jobId");
                    if (!(jobIdArg instanceof String) || ((String) jobIdArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("jobId is required").build();
                    }
                    String jobId = (String) jobIdArg;
                    JobPosting job = jobPostingManager.findByJobId(jobId).orElse(null);
                    if (job == null) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("No vacancy with jobId " + jobId).build();
                    }
                    if (cvGenerationService.getMasterCv().isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("Master CV on /profile is empty — import or paste it first").build();
                    }
                    if (job.getDescription() == null || job.getDescription().length() < DESCRIPTION_SHORT_THRESHOLD) {
                        descriptionRefresher.ensureDescription(job);
                    }
                    Object languageArg = arguments.get("language");
                    String language = languageArg instanceof String s && !s.isBlank() ? s : "English";
                    boolean waitForCompletion = Boolean.TRUE.equals(arguments.get("waitForCompletion"));
                    String taskId = cvGenerationService.enqueue(jobId, language);

                    if (!waitForCompletion) {
                        return toResult(Map.of("taskId", taskId, "status", "PENDING"));
                    }
                    long deadline = System.currentTimeMillis() + CV_GENERATE_WAIT_TIMEOUT_SECONDS * 1000;
                    while (System.currentTimeMillis() < deadline) {
                        Optional<RateLimiterService.PersistedResult> polled = rateLimiterService.pollResult(taskId);
                        if (polled.isPresent()) {
                            RateLimiterService.PersistedResult r = polled.get();
                            if ("DONE".equals(r.status())) {
                                return toResult(r.result());
                            } else if ("NEEDS_INPUT".equals(r.status())) {
                                Map<String, Object> result = new HashMap<>(r.result());
                                result.put("status", "NEEDS_INPUT");
                                return toResult(result);
                            } else {
                                return McpSchema.CallToolResult.builder().isError(true)
                                        .addTextContent("Generation failed: " + r.error()).build();
                            }
                        }
                        try {
                            Thread.sleep(CV_GENERATE_POLL_INTERVAL_MS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return toResult(Map.of("taskId", taskId, "status", "PENDING"));
                        }
                    }
                    return toResult(Map.of("taskId", taskId, "status", "PENDING"));
                })
                .build();
    }

    /** Current stored CV state for a vacancy — see {@link GeneratedCvManager#findByJobId}. */
    private McpServerFeatures.SyncToolSpecification cvGetForVacancyTool(GeneratedCvManager generatedCvManager) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("cv_get_for_vacancy")
                .description("Returns the stored generated CV for jobId: {jobId, language, provider, status "
                        + "(OK/ERROR/NEEDS_INPUT), atsWarning, pendingClarifications, contentJson, hasPdf}. Errors if no "
                        + "generated_cvs row exists yet for this vacancy — use cv_generate_for_vacancy first.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(
                        "jobId", Map.of("type", "string")
                ), "required", List.of("jobId"), "additionalProperties", false))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                    Object jobIdArg = arguments.get("jobId");
                    if (!(jobIdArg instanceof String) || ((String) jobIdArg).isBlank()) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("jobId is required").build();
                    }
                    GeneratedCv cv = generatedCvManager.findByJobId((String) jobIdArg).orElse(null);
                    if (cv == null) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("No generated CV for " + jobIdArg).build();
                    }
                    return toResult(generatedCvMap(cv));
                })
                .build();
    }

    private static final ObjectMapper DEBUG_RESULT_MAPPER = new ObjectMapper().findAndRegisterModules();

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
