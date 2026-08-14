package com.jobsearcher.web;

import com.jobsearcher.manager.ExtensionFieldSelectorManager;
import com.jobsearcher.manager.ExtensionSiteManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.LinkedinReadyDraftManager;
import com.jobsearcher.manager.MarkupManager;
import com.jobsearcher.model.ExtensionFieldSelector;
import com.jobsearcher.model.ExtensionSite;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.LinkedinReadyDraft;
import com.jobsearcher.model.Markup;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.service.BrowserAgentService;
import com.jobsearcher.service.ExtensionDataService;
import com.jobsearcher.service.ExtensionDebugCommandService;
import com.jobsearcher.service.LinkedinChatReplyService;
import com.jobsearcher.service.RateLimiterService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Backs the Chrome extension side panel ({@code chrome-extension/}): read-only vacancy data for the
 * panel to display, plus a small site/xpath selector store the panel writes to while the candidate
 * manually maps page fields to data blocks. Deliberately dumb — no fill logic lives here, see
 * {@link com.jobsearcher.model.ExtensionFieldSelector}.
 */
@RestController
public class ExtensionApiController {

    private static final String MARKUP_DATA_KEY_PREFIX = "markup.";

    private final ExtensionDataService extensionDataService;
    private final ExtensionFieldSelectorManager selectorManager;
    private final ExtensionSiteManager siteManager;
    private final MarkupManager markupManager;
    private final LinkedinChatReplyService linkedinChatReplyService;
    private final LinkedinReadyDraftManager readyDraftManager;
    private final BrowserAgentService browserAgentService;
    private final RateLimiterService rateLimiterService;
    private final JsPropertyManager jsPropertyManager;
    private final ExtensionDebugCommandService debugCommandService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ExtensionApiController(ExtensionDataService extensionDataService,
                                   ExtensionFieldSelectorManager selectorManager,
                                   ExtensionSiteManager siteManager,
                                   MarkupManager markupManager,
                                   LinkedinChatReplyService linkedinChatReplyService,
                                   LinkedinReadyDraftManager readyDraftManager,
                                   BrowserAgentService browserAgentService,
                                   RateLimiterService rateLimiterService,
                                   JsPropertyManager jsPropertyManager,
                                   ExtensionDebugCommandService debugCommandService) {
        this.extensionDataService = extensionDataService;
        this.selectorManager = selectorManager;
        this.siteManager = siteManager;
        this.markupManager = markupManager;
        this.linkedinChatReplyService = linkedinChatReplyService;
        this.readyDraftManager = readyDraftManager;
        this.browserAgentService = browserAgentService;
        this.rateLimiterService = rateLimiterService;
        this.jsPropertyManager = jsPropertyManager;
        this.debugCommandService = debugCommandService;
    }

    public record MarkupFieldView(String xpath, String label, String value) {}

    /**
     * Fields on this domain mapped to a candidate Markup, resolved to their current text — backs the
     * side panel's auto-shown "Page markups" list (independent of any jobId): open a page you've
     * already mapped Markup fields on and the panel offers to fill them straight away.
     */
    @GetMapping("/api/extension/markup-fields")
    public ResponseEntity<List<MarkupFieldView>> markupFields(@RequestParam String domain) {
        Map<Long, Markup> markupsById = markupManager.findAllByDomain(domain).stream()
                .collect(Collectors.toMap(Markup::getId, m -> m));
        List<MarkupFieldView> fields = selectorManager.findByDomain(domain).stream()
                .filter(s -> s.getDataKey() != null && s.getDataKey().startsWith(MARKUP_DATA_KEY_PREFIX))
                .flatMap(s -> {
                    Long markupId;
                    try {
                        markupId = Long.valueOf(s.getDataKey().substring(MARKUP_DATA_KEY_PREFIX.length()));
                    } catch (NumberFormatException e) {
                        return Stream.empty();
                    }
                    Markup markup = markupsById.get(markupId);
                    if (markup == null) {
                        return Stream.empty();
                    }
                    return Stream.of(new MarkupFieldView(s.getXpath(), s.getLabel(), markupManager.resolveMarkup(markup)));
                })
                .toList();
        return ResponseEntity.ok(fields);
    }

    /** All learned sites — first table of the Profile page's "Fields mapping" tab. */
    @GetMapping("/api/extension/sites")
    public ResponseEntity<List<ExtensionSite>> sites() {
        return ResponseEntity.ok(siteManager.findAll());
    }

    @GetMapping("/api/extension/vacancy-data")
    public ResponseEntity<Map<String, Object>> vacancyData(@RequestParam String jobId) {
        List<ExtensionDataService.DataBlock> blocks = extensionDataService.buildBlocks(jobId);
        return ResponseEntity.ok(Map.of("jobId", jobId, "blocks", blocks));
    }

    @GetMapping("/api/extension/selectors")
    public ResponseEntity<List<ExtensionFieldSelector>> selectors(@RequestParam String domain) {
        return ResponseEntity.ok(selectorManager.findByDomain(domain));
    }

    @PostMapping("/api/extension/selectors")
    public ResponseEntity<ExtensionFieldSelector> saveSelector(@RequestBody Map<String, String> body) {
        String domain = body.get("domain");
        String xpath = body.get("xpath");
        String dataKey = body.get("dataKey");
        if (domain == null || domain.isBlank() || xpath == null || xpath.isBlank()
                || dataKey == null || dataKey.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        ExtensionFieldSelector saved = selectorManager.upsert(domain, xpath, dataKey,
                body.get("label"), body.get("elementHint"));
        return ResponseEntity.ok(saved);
    }

    @DeleteMapping("/api/extension/selectors/{id}")
    public ResponseEntity<Void> deleteSelector(@PathVariable Long id) {
        selectorManager.delete(id);
        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    /** Renames a mapping's label from the Profile page's "Fields mapping" table (xpath/dataKey stay put). */
    @PatchMapping("/api/extension/selectors/{id}")
    public ResponseEntity<ExtensionFieldSelector> renameSelector(@PathVariable Long id, @RequestBody Map<String, String> body) {
        String label = body.get("label");
        if (label == null || label.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(selectorManager.updateLabel(id, label));
    }

    /**
     * Drafts a reply to a LinkedIn messaging thread — backs the side panel's "LinkedIn Assistant"
     * panel. Body {@code {messages: [{sender: "them"|"me", text}], instructions?, name?}}, {@code
     * messages} oldest first, scraped from the currently open conversation by the content script.
     * {@code name}, the conversation partner (best-effort, may be absent), is not used for drafting —
     * it only tags the queue entry so it's identifiable on {@code /llm-config} instead of anonymous.
     * Durable/async like every other LLM call in the app ({@link LinkedinChatReplyService}); the
     * caller polls {@link #pollLinkedinChatReply}.
     */
    @PostMapping("/api/extension/linkedin-chat/reply")
    public ResponseEntity<Map<String, String>> suggestLinkedinChatReply(@RequestBody Map<String, Object> body) {
        Object rawMessages = body.get("messages");
        if (!(rawMessages instanceof List<?> rawList) || rawList.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        List<Map<String, String>> messages = new ArrayList<>();
        for (Object o : rawList) {
            if (!(o instanceof Map<?, ?> m)) continue;
            Object sender = m.get("sender");
            Object text = m.get("text");
            messages.add(Map.of(
                    "sender", sender == null ? "" : String.valueOf(sender),
                    "text", text == null ? "" : String.valueOf(text)));
        }
        if (messages.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        String instructions = body.get("instructions") == null ? null : String.valueOf(body.get("instructions"));
        String candidateAnswer = body.get("candidateAnswer") == null ? null : String.valueOf(body.get("candidateAnswer"));
        String name = body.get("name") == null ? null : String.valueOf(body.get("name"));
        String threadId = body.get("threadId") == null ? null : String.valueOf(body.get("threadId"));
        String threadUrl = body.get("threadUrl") == null ? null : String.valueOf(body.get("threadUrl"));
        String folder = body.get("folder") == null ? null : String.valueOf(body.get("folder"));
        String id = linkedinChatReplyService.enqueue(messages, instructions, candidateAnswer, name, threadId, threadUrl, folder);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    public record ReadyDraftView(Long id, String threadId, String threadUrl, String contactName, String folder,
                                  String replyText, boolean confident, String insertedAt,
                                  boolean approvedForSend, String textToSend, boolean sent) {
        static ReadyDraftView of(LinkedinReadyDraft d) {
            return new ReadyDraftView(d.getId(), d.getThreadId(), d.getThreadUrl(), d.getContactName(), d.getFolder(),
                    d.getReplyText(), d.isConfident(), d.getInsertedAt() == null ? null : d.getInsertedAt().toString(),
                    d.isApprovedForSend(), d.textToSend(), d.isSent());
        }
    }

    /** Every not-yet-sent LinkedIn draft — backs the webapp/Android "ready to send" views. Small volume, full snapshot every call (same idiom as {@link com.jobsearcher.web.sync.SyncResponse}'s {@code emailMatches}). */
    @GetMapping("/api/extension/linkedin-chat/ready-drafts")
    public ResponseEntity<List<ReadyDraftView>> readyDrafts() {
        return ResponseEntity.ok(readyDraftManager.findNotSent().stream().map(ReadyDraftView::of).toList());
    }

    /**
     * What {@code background.js}'s fast side-panel poll (and the 1-minute {@code linkedinDraftPoll}
     * alarm fallback when no panel is open) is looking for: drafts approved for immediate send —
     * from the webapp or the Android Notification tab — that the extension hasn't clicked Send on
     * yet. Only the extension can actually click LinkedIn's Send button in the browser, so this is a
     * poll rather than a push in that direction.
     */
    @GetMapping("/api/extension/linkedin-chat/ready-drafts/pending-approval")
    public ResponseEntity<List<ReadyDraftView>> pendingApprovalDrafts() {
        return ResponseEntity.ok(readyDraftManager.findPendingApproval().stream().map(ReadyDraftView::of).toList());
    }

    /** The candidate tapped Send — from the webapp or Android's Notification tab. Body {@code {text?}} carries an edit, if any. */
    @PatchMapping("/api/extension/linkedin-chat/ready-drafts/{id}/approve-send")
    public ResponseEntity<ReadyDraftView> approveSend(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body) {
        String editedText = body == null ? null : body.get("text");
        return readyDraftManager.approveSend(id, editedText)
                .map(d -> ResponseEntity.ok(ReadyDraftView.of(d)))
                .orElse(ResponseEntity.notFound().build());
    }

    /** The extension actually clicked LinkedIn's Send button for this draft — closes the loop back to the webapp/Android. */
    @PatchMapping("/api/extension/linkedin-chat/ready-drafts/{id}/mark-sent")
    public ResponseEntity<ReadyDraftView> markSent(@PathVariable Long id) {
        return readyDraftManager.markSent(id)
                .map(d -> ResponseEntity.ok(ReadyDraftView.of(d)))
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/api/extension/linkedin-chat/reply/poll/{id}")
    public ResponseEntity<Map<String, Object>> pollLinkedinChatReply(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> resp = new HashMap<>();
                    resp.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        resp.put("reply", r.result().get("reply"));
                        resp.put("confident", r.result().get("confident"));
                        if (r.result().containsKey("interpretation")) {
                            resp.put("interpretation", r.result().get("interpretation"));
                        }
                    } else if (!"NEEDS_INPUT".equals(r.status())) {
                        resp.put("error", r.error());
                    }
                    return ResponseEntity.ok(resp);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    /**
     * How often (minutes) {@code background.js}'s periodic alarm scans the LinkedIn messaging inbox for
     * unread conversations — read on side-panel load and every time the background service worker
     * (re)starts, so the alarm always matches whatever was last saved here.
     */
    @GetMapping("/api/extension/linkedin-chat/check-interval")
    public ResponseEntity<Map<String, Integer>> linkedinCheckInterval() {
        int minutes = jsPropertyManager.findById(LinkedinChatReplyService.CHECK_INTERVAL_KEY)
                .map(JsProperty::getValue)
                .flatMap(this::parsePositiveInt)
                .orElse(LinkedinChatReplyService.DEFAULT_CHECK_INTERVAL_MINUTES);
        return ResponseEntity.ok(Map.of("minutes", minutes));
    }

    @PutMapping("/api/extension/linkedin-chat/check-interval")
    public ResponseEntity<Void> saveLinkedinCheckInterval(@RequestBody Map<String, Object> body) {
        Optional<Integer> minutes = parsePositiveInt(String.valueOf(body.get("minutes")));
        if (minutes.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        jsPropertyManager.save(new JsProperty(LinkedinChatReplyService.CHECK_INTERVAL_KEY, String.valueOf(minutes.get())));
        return ResponseEntity.noContent().build();
    }

    /**
     * Auto-send settings for the LinkedIn Auto-Check flow — edited on {@code /prompts}' "LinkedIn Chat
     * Reply" tab (webapp), read fresh by {@code background.js} on every {@code linkedinDraftPoll} alarm
     * tick so a change takes effect on the next tick rather than needing the extension reloaded.
     */
    @GetMapping("/api/extension/linkedin-chat/auto-send-settings")
    public ResponseEntity<Map<String, Object>> linkedinAutoSendSettings() {
        int timeoutSeconds = jsPropertyManager.findById(LinkedinChatReplyService.AUTO_SEND_TIMEOUT_KEY)
                .map(JsProperty::getValue)
                .flatMap(this::parsePositiveInt)
                .orElse(LinkedinChatReplyService.DEFAULT_AUTO_SEND_TIMEOUT_SECONDS);
        boolean autoAnswerEnabled = jsPropertyManager.findById(LinkedinChatReplyService.AUTO_ANSWER_ENABLED_KEY)
                .map(JsProperty::getValue).map(Boolean::parseBoolean).orElse(false);
        return ResponseEntity.ok(Map.of("timeoutSeconds", timeoutSeconds, "autoAnswerEnabled", autoAnswerEnabled));
    }

    /**
     * Decides the single next low-level action (click/type/scroll/navigate/wait/done) for the side
     * panel's goal-directed "Browser Agent" feature — backs {@code background.js}'s {@code AgentRun}
     * read-decide-act loop. Body {@code {goal, url, title, elements: [...], history: [...]}}, where
     * {@code elements} is whatever the content script's {@code AGENT_READ_PAGE} scrape returned and
     * {@code history} is the run's own recent step log; both are re-serialized as-is into the prompt
     * by {@link BrowserAgentService}, this controller never needs to model their shape. Durable/async
     * like every other LLM call in the app; the caller polls {@link #pollAgentStep}.
     */
    @PostMapping("/api/extension/agent/step")
    public ResponseEntity<Map<String, String>> agentStep(@RequestBody Map<String, Object> body) throws Exception {
        Object goal = body.get("goal");
        if (goal == null || String.valueOf(goal).isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        String id = browserAgentService.enqueue(
                String.valueOf(goal),
                body.get("url") == null ? "" : String.valueOf(body.get("url")),
                body.get("title") == null ? "" : String.valueOf(body.get("title")),
                objectMapper.writeValueAsString(body.getOrDefault("elements", java.util.List.of())),
                objectMapper.writeValueAsString(body.getOrDefault("history", java.util.List.of())));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    @GetMapping("/api/extension/agent/step/poll/{id}")
    public ResponseEntity<Map<String, Object>> pollAgentStep(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> resp = new HashMap<>();
                    resp.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        resp.put("action", r.result().get("action"));
                    } else if (!"NEEDS_INPUT".equals(r.status())) {
                        resp.put("error", r.error());
                    }
                    return ResponseEntity.ok(resp);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    /**
     * Polled by {@code sidepanel.js} every couple seconds, only while the side panel is actually open —
     * hands over the next queued MCP debug command ({@link ExtensionDebugCommandService}), if any, for
     * the panel to run against the active tab's content script. Empty body (204) when the queue is
     * empty, which is the overwhelmingly common case: this exists purely so an MCP tool call (Claude
     * Code inspecting a LinkedIn tab, see {@code com.jobsearcher.mcp.ExtensionMcpConfig}) has a way to
     * reach into whatever tab the candidate currently has open.
     */
    @GetMapping("/api/extension/debug/next-command")
    public ResponseEntity<ExtensionDebugCommandService.PendingCommand> nextDebugCommand() {
        return debugCommandService.pollNext()
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.noContent().build());
    }

    /** Reports a debug command's result back, completing the MCP tool call that's blocked waiting on it. */
    @PostMapping("/api/extension/debug/result/{id}")
    public ResponseEntity<Void> completeDebugCommand(@PathVariable String id, @RequestBody Map<String, Object> result) {
        return debugCommandService.complete(id, result)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }

    private Optional<Integer> parsePositiveInt(String raw) {
        try {
            int value = Integer.parseInt(raw.trim());
            return value > 0 ? Optional.of(value) : Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
