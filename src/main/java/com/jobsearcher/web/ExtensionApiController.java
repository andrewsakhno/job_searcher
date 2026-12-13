package com.jobsearcher.web;

import com.jobsearcher.manager.AppliedVacancyManager;
import com.jobsearcher.manager.ApplyFlowManager;
import com.jobsearcher.manager.BrowserAgentLogManager;
import com.jobsearcher.manager.ExtensionFieldSelectorManager;
import com.jobsearcher.manager.ExtensionSiteManager;
import com.jobsearcher.manager.FacebookPostManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.LinkedinBotLogManager;
import com.jobsearcher.manager.LinkedinChatAttachmentManager;
import com.jobsearcher.manager.LinkedinChatMessageManager;
import com.jobsearcher.manager.LinkedinContactClassificationManager;
import com.jobsearcher.manager.LinkedinManagedContactManager;
import com.jobsearcher.manager.LinkedinReadyDraftManager;
import com.jobsearcher.manager.MarkupManager;
import com.jobsearcher.model.ApplyFlow;
import com.jobsearcher.model.ApplyFlowStepAction;
import com.jobsearcher.model.BrowserAgentLog;
import com.jobsearcher.model.ChatControlCommand;
import com.jobsearcher.model.ExtensionFieldSelector;
import com.jobsearcher.model.ExtensionSite;
import com.jobsearcher.model.FacebookPost;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.LinkedinBotLog;
import com.jobsearcher.model.LinkedinChatAttachment;
import com.jobsearcher.model.LinkedinChatMessage;
import com.jobsearcher.model.LinkedinContactClassification;
import com.jobsearcher.model.LinkedinManagedContact;
import com.jobsearcher.model.LinkedinMessageStatus;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.LinkedinReadyDraft;
import com.jobsearcher.model.Markup;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.service.ApplyFlowBridgeService;
import com.jobsearcher.service.AtsPlatformDetector;
import com.jobsearcher.service.BrowserAgentService;
import com.jobsearcher.service.ChatControlBridgeService;
import com.jobsearcher.service.ExtensionDataService;
import com.jobsearcher.service.ExtensionDebugCommandService;
import com.jobsearcher.service.FacebookPostRelevanceService;
import com.jobsearcher.service.FacebookPostSummaryService;
import com.jobsearcher.service.LinkedinAgentStatusService;
import com.jobsearcher.service.LinkedinChatReplyService;
import com.jobsearcher.service.LinkedinChatSendService;
import com.jobsearcher.service.LinkedinContactSummaryService;
import com.jobsearcher.service.LinkedinCvIntentClassifierService;
import com.jobsearcher.service.RateLimiterService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
    private final LinkedinBotLogManager botLogManager;
    private final LinkedinManagedContactManager managedContactManager;
    private final LinkedinChatMessageManager chatMessageManager;
    private final LinkedinChatAttachmentManager chatAttachmentManager;
    private final LinkedinContactClassificationManager classificationManager;
    private final LinkedinCvIntentClassifierService cvIntentClassifierService;
    private final LinkedinContactSummaryService contactSummaryService;
    private final LinkedinAgentStatusService agentStatusService;
    private final BrowserAgentService browserAgentService;
    private final BrowserAgentLogManager browserAgentLogManager;
    private final RateLimiterService rateLimiterService;
    private final JsPropertyManager jsPropertyManager;
    private final ExtensionDebugCommandService debugCommandService;
    private final ChatControlBridgeService chatControlBridgeService;
    private final LinkedinChatSendService chatSendService;
    private final FacebookPostManager facebookPostManager;
    private final FacebookPostRelevanceService facebookPostRelevanceService;
    private final FacebookPostSummaryService facebookPostSummaryService;
    private final ApplyFlowBridgeService applyFlowBridgeService;
    private final ApplyFlowManager applyFlowManager;
    private final AtsPlatformDetector atsPlatformDetector;
    private final JobPostingManager jobPostingManager;
    private final AppliedVacancyManager appliedVacancyManager;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ExtensionApiController(ExtensionDataService extensionDataService,
                                   ExtensionFieldSelectorManager selectorManager,
                                   ExtensionSiteManager siteManager,
                                   MarkupManager markupManager,
                                   LinkedinChatReplyService linkedinChatReplyService,
                                   LinkedinReadyDraftManager readyDraftManager,
                                   LinkedinBotLogManager botLogManager,
                                   LinkedinManagedContactManager managedContactManager,
                                   LinkedinChatMessageManager chatMessageManager,
                                   LinkedinChatAttachmentManager chatAttachmentManager,
                                   LinkedinContactClassificationManager classificationManager,
                                   LinkedinCvIntentClassifierService cvIntentClassifierService,
                                   LinkedinContactSummaryService contactSummaryService,
                                   LinkedinAgentStatusService agentStatusService,
                                   BrowserAgentService browserAgentService,
                                   BrowserAgentLogManager browserAgentLogManager,
                                   RateLimiterService rateLimiterService,
                                   JsPropertyManager jsPropertyManager,
                                   ExtensionDebugCommandService debugCommandService,
                                   ChatControlBridgeService chatControlBridgeService,
                                   LinkedinChatSendService chatSendService,
                                   FacebookPostManager facebookPostManager,
                                   FacebookPostRelevanceService facebookPostRelevanceService,
                                   FacebookPostSummaryService facebookPostSummaryService,
                                   ApplyFlowBridgeService applyFlowBridgeService,
                                   ApplyFlowManager applyFlowManager,
                                   AtsPlatformDetector atsPlatformDetector,
                                   JobPostingManager jobPostingManager,
                                   AppliedVacancyManager appliedVacancyManager) {
        this.extensionDataService = extensionDataService;
        this.selectorManager = selectorManager;
        this.siteManager = siteManager;
        this.markupManager = markupManager;
        this.linkedinChatReplyService = linkedinChatReplyService;
        this.readyDraftManager = readyDraftManager;
        this.botLogManager = botLogManager;
        this.managedContactManager = managedContactManager;
        this.chatMessageManager = chatMessageManager;
        this.chatAttachmentManager = chatAttachmentManager;
        this.classificationManager = classificationManager;
        this.cvIntentClassifierService = cvIntentClassifierService;
        this.contactSummaryService = contactSummaryService;
        this.agentStatusService = agentStatusService;
        this.browserAgentService = browserAgentService;
        this.browserAgentLogManager = browserAgentLogManager;
        this.rateLimiterService = rateLimiterService;
        this.jsPropertyManager = jsPropertyManager;
        this.debugCommandService = debugCommandService;
        this.chatControlBridgeService = chatControlBridgeService;
        this.chatSendService = chatSendService;
        this.facebookPostManager = facebookPostManager;
        this.facebookPostRelevanceService = facebookPostRelevanceService;
        this.facebookPostSummaryService = facebookPostSummaryService;
        this.applyFlowBridgeService = applyFlowBridgeService;
        this.applyFlowManager = applyFlowManager;
        this.atsPlatformDetector = atsPlatformDetector;
        this.jobPostingManager = jobPostingManager;
        this.appliedVacancyManager = appliedVacancyManager;
    }

    /** Single source of truth for the ATS host-suffix table (AtsPlatformDetector) — background.js's batch runner asks here instead of keeping its own copy, so the two can never drift. */
    @GetMapping("/api/extension/apply-flow/platform-key")
    public Map<String, String> applyFlowPlatformKey(@RequestParam String host) {
        return Map.of("platformKey", atsPlatformDetector.resolvePlatformKey(host));
    }

    public record ApplyFlowView(String platformKey, String domain, String status, int version,
                                 Integer brokenStepIndex, boolean variant, List<com.jobsearcher.model.ApplyFlowStep> steps) {}

    /**
     * Read side for {@code background.js}'s {@code ApplyFlowRun} replay engine — deliberately plain
     * REST rather than the apply-flow MCP bridge above: replaying a flow is a pure DB read plus direct
     * {@code AGENT_EXECUTE_ACTION} messages the batch runner already sends itself, with no MCP client or
     * external model in the loop, so there's nothing here for the bridge's claim/SSE dance to add.
     *
     * <p>{@code domain} (the page's actual landing host) is optional for backward compatibility but
     * should always be passed once known — it's the "signature" {@link ApplyFlowManager#findByPlatformKeyAndDomain}
     * uses to pick a matching {@code ApplyFlowVariant} over the platform's default flow.
     */
    @GetMapping("/api/extension/apply-flow")
    public ResponseEntity<ApplyFlowView> getApplyFlow(@RequestParam String platformKey,
                                                        @RequestParam(required = false) String domain) {
        ApplyFlowManager.ResolvedFlow flow = applyFlowManager.findByPlatformKeyAndDomain(platformKey, domain).orElse(null);
        if (flow == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(new ApplyFlowView(flow.platformKey(), flow.domain(), flow.status().name(),
                flow.version(), flow.brokenStepIndex(), flow.variant(), applyFlowManager.deserializeSteps(flow.stepsJson())));
    }

    /** The replay engine's own failure report: a step's selector no longer resolves, so this platform's flow needs a repair recording session before the batch runner will try it again. */
    @PatchMapping("/api/extension/apply-flow/broken")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markApplyFlowBroken(@RequestParam String platformKey, @RequestParam int stepIndex,
                                     @RequestParam(required = false) String domain) {
        applyFlowManager.markBroken(platformKey, domain, stepIndex);
    }

    /** The replay engine's own success report — bumps lastUsedAt for visibility, nothing branches on it yet. */
    @PatchMapping("/api/extension/apply-flow/touched")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void touchApplyFlow(@RequestParam String platformKey, @RequestParam(required = false) String domain) {
        applyFlowManager.touchUsed(platformKey, domain);
    }

    // ---- Manual (user-driven) apply-flow recording -------------------------------------------------
    // Called directly by background.js while a human fills out a real application form themselves —
    // content.js's passive DOM recorder reports each observed action here. Deliberately plain REST, no
    // MCP bridge involved: unlike the apply_flow_* MCP tools below, no external model is ever in this
    // loop. Persists into the exact same ApplyFlow/ApplyFlowManager the MCP-driven recording path uses,
    // so replay (ApplyFlowRun) and repair don't need to know which path recorded a given flow.

    public record ApplyFlowRecordStartRequest(Long tabId, String jobId, String host, Integer resumeFromStepIndex) {}

    @PostMapping("/api/extension/apply-flow/record/start")
    public ResponseEntity<Map<String, Object>> startApplyFlowRecording(@RequestBody ApplyFlowRecordStartRequest request) {
        String platformKey = atsPlatformDetector.resolvePlatformKey(request.host());
        applyFlowManager.openSession(request.tabId(), request.jobId(), platformKey, request.host());
        applyFlowManager.startRecording(request.tabId(), request.resumeFromStepIndex());
        Map<String, Object> existingFlowView = applyFlowManager.findByPlatformKey(platformKey)
                .<Map<String, Object>>map(flow -> Map.of(
                        "status", flow.getStatus().name(),
                        "stepCount", applyFlowManager.deserializeSteps(flow.getStepsJson()).size(),
                        "brokenStepIndex", flow.getBrokenStepIndex() == null ? -1 : flow.getBrokenStepIndex()))
                .orElse(null);
        Map<String, Object> result = new HashMap<>();
        result.put("platformKey", platformKey);
        result.put("domain", request.host());
        result.put("existingFlow", existingFlowView);
        return ResponseEntity.ok(result);
    }

    public record ApplyFlowRecordTransferRequest(Long oldTabId, Long newTabId) {}

    /** Called when the recording tab spawns a new tab (e.g. "Apply" opens the ATS's form via target="_blank") so the session — and everything typed afterward — keeps being captured. */
    @PostMapping("/api/extension/apply-flow/record/transfer")
    public ResponseEntity<Map<String, Object>> transferApplyFlowRecording(@RequestBody ApplyFlowRecordTransferRequest request) {
        applyFlowManager.transferSession(request.oldTabId(), request.newTabId());
        return ResponseEntity.ok(Map.of("ok", true));
    }

    public record ApplyFlowRecordStepRequest(Long tabId, String action, String selectorPrimary, String recordedValue) {}

    /** action is an {@link ApplyFlowStepAction} name — content.js only ever sends CLICK/TYPE/UPLOAD_FILE, never NAVIGATE/WAIT (those are MCP-driven-recording-only). */
    @PostMapping("/api/extension/apply-flow/record/step")
    public ResponseEntity<Map<String, Object>> recordApplyFlowStep(@RequestBody ApplyFlowRecordStepRequest request) {
        ApplyFlowStepAction action;
        try {
            action = ApplyFlowStepAction.valueOf(request.action());
        } catch (IllegalArgumentException | NullPointerException e) {
            return ResponseEntity.badRequest().build();
        }
        applyFlowManager.appendRecordedStep(request.tabId(), action, request.selectorPrimary(), request.recordedValue());
        ApplyFlowManager.RecordingSession session = applyFlowManager.getSession(request.tabId());
        return ResponseEntity.ok(Map.of("stepCount", session == null ? 0 : session.draftSteps.size()));
    }

    /**
     * {@code finalUrl} (the tab's URL when recording finished, if known) decides repair-vs-variant in
     * {@link ApplyFlowManager#finishRecording} — see that method's javadoc. {@code jobId}/{@code
     * markAppliedOnFinish} are set only by the human-takeover path (a replay failure that auto-armed this
     * recording session, see {@code background.js}'s {@code ApplyFlowRun}): when {@code true} and the
     * recording succeeded, this vacancy is marked applied exactly like a successful {@code REPLAY_FLOW}
     * would have, via the same {@link #markJobApplied} helper {@link #completeApplyFlowCommand} uses —
     * the ordinary candidate-triggered "Record"/"Repair" button flow never sets this, since recording a
     * flow there doesn't itself mean the candidate finished applying to that specific vacancy.
     */
    public record ApplyFlowRecordFinishRequest(Long tabId, boolean success, String finalUrl,
                                                 String jobId, boolean markAppliedOnFinish) {}

    @PostMapping("/api/extension/apply-flow/record/finish")
    public ResponseEntity<Map<String, Object>> finishApplyFlowRecording(@RequestBody ApplyFlowRecordFinishRequest request) {
        boolean ok = applyFlowManager.finishRecording(request.tabId(), request.success(), request.finalUrl());
        if (ok && request.success() && request.markAppliedOnFinish() && request.jobId() != null) {
            markJobApplied(request.jobId());
        }
        return ResponseEntity.ok(Map.of("ok", ok));
    }

    // ---- Apply-flow bridge (apply_flow_* MCP tools -> side panel) ----------------------------------
    // Structural twin of the chat-control endpoints above (see ChatControlBridgeService), routed by
    // tabId instead of a LinkedIn threadId — see ApplyFlowCommand's javadoc for why.

    @GetMapping(path = "/api/extension/apply-flow/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter applyFlowStream() {
        return applyFlowBridgeService.subscribe();
    }

    @GetMapping("/api/extension/apply-flow/pending")
    public ResponseEntity<List<Map<String, Object>>> pendingApplyFlowCommands() {
        List<Map<String, Object>> views = applyFlowBridgeService.pendingCatchup().stream()
                .map(c -> {
                    Map<String, Object> view = new HashMap<>();
                    view.put("id", c.getId());
                    view.put("type", c.getType());
                    view.put("tabId", c.getTabId());
                    try {
                        view.put("payload", objectMapper.readValue(c.getPayloadJson(), Map.class));
                    } catch (Exception e) {
                        view.put("payload", Map.of());
                    }
                    return view;
                })
                .toList();
        return ResponseEntity.ok(views);
    }

    @PostMapping("/api/extension/apply-flow/claim/{id}")
    public ResponseEntity<Void> claimApplyFlowCommand(@PathVariable Long id) {
        return applyFlowBridgeService.claim(id)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    /**
     * Reports an apply-flow command's result back, completing the MCP tool call blocked on {@link
     * ApplyFlowBridgeService#dispatchAndWait}. A REPLAY_FLOW command's own successful result (the only
     * command type that ever carries {@code jobId}) additionally drives the vacancy's own state forward
     * here, server-side, so an external MCP client driving {@code apply_flow_execute_marked} never needs
     * a second round-trip: {@code marked=false}/{@code appliedAt=now} on {@link JobPosting} (mirroring
     * {@code JobApiController#applyJob}), plus {@link ApplyFlowManager#touchUsed} on the platform's flow.
     */
    @PostMapping("/api/extension/apply-flow/result/{id}")
    public ResponseEntity<Void> completeApplyFlowCommand(@PathVariable Long id, @RequestBody Map<String, Object> result) {
        boolean error = Boolean.TRUE.equals(result.get("error")) || result.get("errorMessage") != null;
        boolean completed = applyFlowBridgeService.complete(id, result, error);
        if (completed && !error && Boolean.TRUE.equals(result.get("ok")) && result.get("jobId") instanceof String jobId) {
            markJobApplied(jobId);
            if (result.get("platformKey") instanceof String platformKey) {
                applyFlowManager.touchUsed(platformKey, result.get("domain") instanceof String d ? d : null);
            }
        }
        return completed ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    /**
     * Marks one vacancy applied+unmarked the same way a successful auto-apply always has ({@code
     * marked=false}, {@code appliedAt=now}, mirroring {@code JobApiController#applyJob}) — shared by
     * both places auto-apply can finish successfully: a clean {@code REPLAY_FLOW} ({@link
     * #completeApplyFlowCommand}) and a human-takeover recording that resolved a broken one ({@link
     * #finishApplyFlowRecording}).
     */
    private void markJobApplied(String jobId) {
        jobPostingManager.findByJobId(jobId).ifPresent(job -> {
            job.setMarked(false);
            job.setAppliedAt(LocalDateTime.now());
            job.setLastModifiedAt(LocalDateTime.now());
            jobPostingManager.save(job);
            appliedVacancyManager.recordApplication(job);
        });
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
        // True only from sidepanel.js#draftLinkedinReply — the side panel is open and already renders a
        // confident=false result live via its own proposed-answer box. Every background watch
        // (checkManagedContinuation/checkCurrentUserConversation/runLinkedinCheck) leaves this false/absent
        // so a low-confidence result gets durably persisted instead — see LinkedinChatReplyService#enqueue's
        // `liveAnswerBox` param.
        boolean liveAnswerBox = Boolean.TRUE.equals(body.get("liveAnswerBox"));
        // Set by the Chrome extension caller (background.js/sidepanel.js) so the server-side diagnostic
        // log (RateLimiterService#enqueuePersisted) can show which watch/button triggered this draft —
        // see e.g. checkManagedContinuation/checkCurrentUserConversation/runLinkedinCheck/draftLinkedinReply.
        String source = body.get("source") == null ? "chrome-extension:unspecified /reply caller" : String.valueOf(body.get("source"));
        String id = linkedinChatReplyService.enqueue(messages, instructions, candidateAnswer, name, threadId, threadUrl, folder, liveAnswerBox, null, source);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    /**
     * First Start click for a contact adds it here — from then on {@code chrome-extension/background.js}'s
     * {@code checkManagedContinuation} keeps drafting (and, unless Agent mode is Manual, sending) replies
     * for this thread without the Start button, see {@link LinkedinManagedContactManager}. Idempotent —
     * a later call for an already-managed thread only backfills a still-blank {@code contactName}/{@code threadUrl}.
     */
    @PostMapping("/api/extension/linkedin-chat/managed")
    public ResponseEntity<Map<String, Object>> markLinkedinManaged(@RequestBody Map<String, String> body) {
        String threadId = body.get("threadId");
        if (threadId == null || threadId.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        managedContactManager.markManaged(threadId, body.get("threadUrl"), body.get("contactName"));
        return ResponseEntity.ok(Map.of("managed", true));
    }

    /**
     * Whether this thread is already on the managed list — background.js/sidepanel.js check this on
     * every LinkedIn conversation tab change to decide whether the Start button shows. {@code external}
     * (see {@link LinkedinManagedContactManager#isExternal}) is true while an MCP client is actively
     * driving this thread — background.js checks it too, right alongside {@code managed}, to suppress
     * its own LLM-drafting auto-continuation for exactly this thread while that's the case.
     */
    @GetMapping("/api/extension/linkedin-chat/managed")
    public ResponseEntity<Map<String, Object>> isLinkedinManaged(@RequestParam String threadId) {
        return ResponseEntity.ok(Map.of(
                "managed", managedContactManager.isManaged(threadId),
                "external", managedContactManager.isExternal(threadId)));
    }

    /** Presence heartbeat: background.js posts this whenever the focused browser window enters/leaves a given managed thread — tracked purely for webapp-side history/monitoring, see {@link com.jobsearcher.model.LinkedinManagedContact#isInService()}. */
    @PostMapping("/api/extension/linkedin-chat/presence")
    public ResponseEntity<Void> updateLinkedinPresence(@RequestBody Map<String, Object> body) {
        Object threadIdObj = body.get("threadId");
        String threadId = threadIdObj == null ? null : String.valueOf(threadIdObj);
        boolean inService = Boolean.TRUE.equals(body.get("inService"));
        if (threadId != null && !threadId.isBlank()) {
            managedContactManager.setInService(threadId, inService);
        }
        return ResponseEntity.ok().build();
    }

    /**
     * Appends whatever's new since the last scrape of this thread — see
     * {@link LinkedinChatMessageManager#appendNew}. Called by the extension (fire-and-forget) on every
     * successful LinkedIn chat scrape for a managed contact: the Start-click scrape in sidepanel.js and
     * background.js's {@code checkManagedContinuation} both post here, independent of whether that scrape
     * actually needed a new draft — this is a durable transcript, not a draft trigger.
     */
    @PostMapping("/api/extension/linkedin-chat/history")
    public ResponseEntity<Map<String, Object>> appendLinkedinChatHistory(@RequestBody Map<String, Object> body) {
        String threadId = body.get("threadId") == null ? null : String.valueOf(body.get("threadId"));
        Object rawMessages = body.get("messages");
        if (threadId == null || threadId.isBlank() || !(rawMessages instanceof List<?> rawList)) {
            return ResponseEntity.badRequest().build();
        }
        List<Map<String, String>> messages = new ArrayList<>();
        // Position-aligned with `messages` (see the appendNew loop below) — carries each scraped message's
        // {name, url} or {name, buttonId} attachment metadata, if any, straight from
        // content.js#findLinkedInMessageAttachments. Kept as a side list rather than folded into
        // `messages` itself since appendNew's own dedup/matching logic only ever compares sender+text.
        List<List<Map<String, Object>>> attachmentsByIndex = new ArrayList<>();
        for (Object o : rawList) {
            if (!(o instanceof Map<?, ?> m)) continue;
            Object sender = m.get("sender");
            Object text = m.get("text");
            messages.add(Map.of(
                    "sender", sender == null ? "" : String.valueOf(sender),
                    "text", text == null ? "" : String.valueOf(text)));
            List<Map<String, Object>> attachments = new ArrayList<>();
            if (m.get("attachments") instanceof List<?> rawAttachments) {
                for (Object a : rawAttachments) {
                    if (!(a instanceof Map<?, ?> am)) continue;
                    Object name = am.get("name");
                    Object url = am.get("url");
                    Object buttonId = am.get("buttonId");
                    boolean hasUrl = url != null && !String.valueOf(url).isBlank();
                    boolean hasButtonId = buttonId != null && !String.valueOf(buttonId).isBlank();
                    // A card with neither is LinkedIn's own JS-only "download" button case (see
                    // content.js#findLinkedInMessageAttachments) — buttonId re-finds it in the live DOM
                    // instead of a stable href, since it never had one.
                    if (!hasUrl && !hasButtonId) continue;
                    Map<String, Object> attachment = new HashMap<>();
                    attachment.put("name", name == null ? "attachment" : String.valueOf(name));
                    if (hasUrl) attachment.put("url", String.valueOf(url));
                    if (hasButtonId) attachment.put("buttonId", String.valueOf(buttonId));
                    attachments.add(attachment);
                }
            }
            attachmentsByIndex.add(attachments);
        }
        List<LinkedinChatMessage> newRows = chatMessageManager.appendNew(threadId, messages);
        // A genuinely new message (either side) is fresh engagement — resets the staleness clock that
        // gates LinkedinManagedContactManager#isManaged, so this thread doesn't go stale between now and
        // whenever the candidate actually reads/replies to it.
        if (!newRows.isEmpty()) {
            managedContactManager.touchLastMessage(threadId);
            agentStatusService.publishHistoryUpdated(threadId);
        }
        // POC: tag every new message from the contact (not the candidate's own) with whether they're
        // asking for a CV — see LinkedinCvIntentClassifierService. Fire-and-forget, same as this whole
        // endpoint; the classified transcript is what's being validated, nothing downstream consumes it yet.
        for (LinkedinChatMessage row : newRows) {
            if (!"me".equals(row.getSender())) {
                // row.getPosition() is the row's global DB slot, which runs ahead of this batch's own
                // indices whenever pending DRAFT rows (queued auto-replies not yet sent/visible on the
                // page) inflate existingRows.size() in appendNew — clamp to what this scrape actually has.
                int toIndex = Math.min(row.getPosition() + 1, messages.size());
                cvIntentClassifierService.enqueue(threadId, row.getPosition(), messages.subList(0, toIndex));
            }
        }
        // Tells the extension which just-appended rows still need their attachment bytes fetched and
        // uploaded (see downloadLinkedInAttachment + POST .../attachment below) — the backend can't fetch
        // these URLs itself, it has no LinkedIn session. Only genuinely new rows are reported: a row this
        // call merely promoted from DRAFT (the candidate's own sent reply) never carries attachments.
        List<Map<String, Object>> pendingAttachments = new ArrayList<>();
        for (LinkedinChatMessage row : newRows) {
            List<Map<String, Object>> attachments = row.getPosition() < attachmentsByIndex.size()
                    ? attachmentsByIndex.get(row.getPosition()) : List.of();
            for (Map<String, Object> attachment : attachments) {
                Map<String, Object> pending = new HashMap<>(attachment);
                pending.put("chatMessageId", row.getId());
                pendingAttachments.add(pending);
            }
        }
        Map<String, Object> result = new HashMap<>();
        result.put("appended", newRows.size());
        result.put("pendingAttachments", pendingAttachments);
        return ResponseEntity.ok(result);
    }

    /**
     * The extension calls this once per {@code pendingAttachments} entry from the response above, after
     * fetching the file's actual bytes in the page's own origin ({@code
     * content.js#downloadLinkedInAttachment}) — this backend has no LinkedIn session of its own and could
     * never fetch {@code sourceUrl} directly. {@code chatMessageId} pins the file to the exact transcript
     * row it belongs to (see {@link LinkedinChatAttachment}).
     */
    @PostMapping("/api/extension/linkedin-chat/attachment")
    public ResponseEntity<Map<String, Object>> uploadLinkedinChatAttachment(@RequestBody Map<String, Object> body) {
        String threadId = body.get("threadId") == null ? null : String.valueOf(body.get("threadId"));
        Object chatMessageIdObj = body.get("chatMessageId");
        Object dataBase64Obj = body.get("dataBase64");
        if (threadId == null || threadId.isBlank() || !(chatMessageIdObj instanceof Number)
                || !(dataBase64Obj instanceof String dataBase64) || dataBase64.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        byte[] data;
        try {
            data = Base64.getDecoder().decode(dataBase64);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        Long chatMessageId = ((Number) chatMessageIdObj).longValue();
        String fileName = body.get("name") == null ? "attachment" : String.valueOf(body.get("name"));
        String contentType = body.get("contentType") == null ? null : String.valueOf(body.get("contentType"));
        String sourceUrl = body.get("url") == null ? null : String.valueOf(body.get("url"));
        LinkedinChatAttachment saved = chatAttachmentManager.save(threadId, chatMessageId, sourceUrl, fileName, contentType, data);
        return ResponseEntity.ok(Map.of("id", saved.getId()));
    }

    /** Streams one attachment's raw bytes for the Profile page's "Recent activity" chat pane (and anyone else with the id, e.g. an MCP client using chat_download_attachment's returned downloadUrl). */
    @GetMapping("/api/extension/linkedin-chat/attachment/{id}/download")
    public ResponseEntity<byte[]> downloadLinkedinChatAttachment(@PathVariable Long id) {
        Optional<LinkedinChatAttachment> attachment = chatAttachmentManager.findById(id);
        if (attachment.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        LinkedinChatAttachment a = attachment.get();
        MediaType mediaType = a.getContentType() != null ? MediaType.parseMediaType(a.getContentType()) : MediaType.APPLICATION_OCTET_STREAM;
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(a.getFileName()).build().toString())
                .body(a.getData());
    }

    /**
     * The Profile page's own composer (the web-side counterpart to the {@code chat_send_message} MCP
     * tool) — lets the candidate type a message and/or pick an image or document straight from the
     * webapp and have the extension's side panel actually send it into LinkedIn, without touching the
     * side panel UI at all. Body {@code {threadId, text?, attachments?: [{fileName, contentType,
     * dataBase64}]}}; delegates every bit of the actual work (dispatch, external-control marking,
     * transcript/attachment persistence) to {@link LinkedinChatSendService} so this path and the MCP tool
     * can never drift apart.
     */
    @PostMapping("/api/extension/linkedin-chat/send")
    public ResponseEntity<Map<String, Object>> sendLinkedinChatMessage(@RequestBody Map<String, Object> body) {
        String threadId = body.get("threadId") == null ? null : String.valueOf(body.get("threadId"));
        if (threadId == null || threadId.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        String text = body.get("text") == null ? "" : String.valueOf(body.get("text"));
        List<LinkedinChatSendService.AttachmentInput> attachments = new ArrayList<>();
        Object attachmentsObj = body.get("attachments");
        if (attachmentsObj instanceof List<?> rawList) {
            for (Object o : rawList) {
                if (!(o instanceof Map<?, ?> m)) continue;
                Object fileName = m.get("fileName");
                Object dataBase64 = m.get("dataBase64");
                if (!(fileName instanceof String) || !(dataBase64 instanceof String)) {
                    return ResponseEntity.badRequest().build();
                }
                Object contentType = m.get("contentType");
                attachments.add(new LinkedinChatSendService.AttachmentInput(
                        (String) fileName, contentType instanceof String ct ? ct : null, (String) dataBase64));
            }
        }
        LinkedinChatSendService.SendOutcome outcome = chatSendService.send(threadId, text, attachments);
        Map<String, Object> result = new HashMap<>();
        result.put("sent", outcome.sent());
        result.put("attachmentResults", outcome.attachmentResults());
        if (outcome.error() != null) {
            result.put("error", outcome.error());
        }
        return ResponseEntity.ok(result);
    }

    public record AttachmentView(Long id, String fileName, String contentType, long fileSize) {
        static AttachmentView of(LinkedinChatAttachment a) {
            return new AttachmentView(a.getId(), a.getFileName(), a.getContentType(), a.getFileSize());
        }
    }

    public record ChatMessageView(String sender, String text, String createdAt, String status,
                                   Long readyDraftId, boolean cancelled, List<AttachmentView> attachments) {
        static ChatMessageView of(LinkedinChatMessage m, boolean cancelled, List<LinkedinChatAttachment> attachments) {
            return new ChatMessageView(m.getSender(), m.getText(), m.getCreatedAt() == null ? null : m.getCreatedAt().toString(),
                    m.getStatus() == null ? null : m.getStatus().name(), m.getReadyDraftId(), cancelled,
                    attachments.stream().map(AttachmentView::of).toList());
        }
    }

    /**
     * Full durable transcript for one managed thread, oldest first — webapp-side monitoring view backing
     * {@link LinkedinChatMessageManager}. Each still-{@code DRAFT} row's {@code cancelled} flag is
     * resolved from its backing {@link LinkedinReadyDraft} (see {@link LinkedinChatMessage#getReadyDraftId()})
     * so the Recent-activity chat pane can render/toggle the "don't send this" marker directly on the
     * bubble without a second round-trip.
     */
    @GetMapping("/api/extension/linkedin-chat/history")
    public ResponseEntity<List<ChatMessageView>> linkedinChatHistory(@RequestParam String threadId) {
        return ResponseEntity.ok(chatMessageManager.findHistory(threadId).stream()
                .map(m -> ChatMessageView.of(m, m.getReadyDraftId() != null
                                && readyDraftManager.findById(m.getReadyDraftId()).map(LinkedinReadyDraft::isCancelled).orElse(false),
                        chatAttachmentManager.findByChatMessageId(m.getId())))
                .toList());
    }

    public record ManagedContactView(Long id, String threadId, String threadUrl, String contactName,
                                      boolean inService, String lastSeenAt, String lastMessageAt, String createdAt,
                                      String summaryText, boolean summaryQueued, String summaryError) {
        static ManagedContactView of(LinkedinManagedContact c, boolean summaryQueued, String summaryError) {
            return new ManagedContactView(c.getId(), c.getThreadId(), c.getThreadUrl(), c.getContactName(),
                    c.isInService(), c.getLastSeenAt() == null ? null : c.getLastSeenAt().toString(),
                    c.getLastMessageAt() == null ? null : c.getLastMessageAt().toString(),
                    c.getCreatedAt() == null ? null : c.getCreatedAt().toString(),
                    c.getSummaryText(), summaryQueued, summaryError);
        }
    }

    /**
     * Every managed contact, most recently active first — backs the Profile page's LinkedIn Agent "Recent
     * activity" chat view (left-hand contact list). {@code summaryQueued} is fetched once per page render
     * (see {@link LinkedinContactSummaryService#queuedThreadIds()}) rather than per row, so restoring the
     * "waiting…" summarize-widget state on a page load costs one extra query, not N — same idiom as
     * {@code FacebookGroupsController}'s summarize column.
     */
    @GetMapping("/api/extension/linkedin-chat/managed-contacts")
    public ResponseEntity<List<ManagedContactView>> managedContacts() {
        Set<String> summaryQueuedIds = contactSummaryService.queuedThreadIds();
        return ResponseEntity.ok(managedContactManager.findAll().stream()
                .map(c -> ManagedContactView.of(c, summaryQueuedIds.contains(c.getThreadId()), contactSummaryService.getLastError(c.getThreadId())))
                .toList());
    }

    /**
     * Enqueues a {@link LinkedinContactSummaryService} gist of a managed contact's transcript so far — the
     * "summarize" widget on the Profile page's "Recent activity" pill. Async request-reply: the client
     * polls {@link #contactSummaryStatus} until {@code queued} turns false, see {@code profile.js}.
     */
    @PostMapping("/api/extension/linkedin-chat/summary")
    public ResponseEntity<Map<String, Object>> summarizeContact(@RequestBody Map<String, String> body) {
        String threadId = body.get("threadId");
        if (threadId == null || threadId.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        contactSummaryService.enqueue(threadId);
        return ResponseEntity.accepted().body(Map.of("queued", true));
    }

    @GetMapping("/api/extension/linkedin-chat/summary")
    public ResponseEntity<Map<String, Object>> contactSummaryStatus(@RequestParam String threadId) {
        Optional<LinkedinManagedContact> contact = managedContactManager.findByThreadId(threadId);
        Map<String, Object> body = new HashMap<>();
        body.put("summary", contact.map(LinkedinManagedContact::getSummaryText).orElse(null));
        body.put("queued", contactSummaryService.isQueued(threadId));
        body.put("error", contactSummaryService.getLastError(threadId));
        return ResponseEntity.ok(body);
    }

    /** Body {@code {threadId, summary}} — overwrites the stored summary verbatim, either the candidate's own edit or a re-save of the LLM's text. */
    @PutMapping("/api/extension/linkedin-chat/summary")
    public ResponseEntity<Void> saveContactSummary(@RequestBody Map<String, String> body) {
        String threadId = body.get("threadId");
        if (threadId == null || threadId.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        managedContactManager.saveSummary(threadId, body.getOrDefault("summary", ""));
        return ResponseEntity.noContent().build();
    }

    /** Clears the stored summary (and any queued-but-not-run request) — lets the widget go back to its button state and be regenerated. */
    @DeleteMapping("/api/extension/linkedin-chat/summary")
    public ResponseEntity<Void> clearContactSummary(@RequestParam String threadId) {
        contactSummaryService.clear(threadId);
        return ResponseEntity.noContent().build();
    }

    /** Candidate-initiated removal from the Profile page's chat view — deletes the contact AND its full {@link LinkedinChatMessage} history, unlike every other write in this class which never hard-deletes a managed contact. */
    @DeleteMapping("/api/extension/linkedin-chat/managed-contacts/{threadId}")
    public ResponseEntity<Void> deleteManagedContact(@PathVariable String threadId) {
        chatMessageManager.deleteHistory(threadId);
        chatAttachmentManager.deleteByThreadId(threadId);
        classificationManager.deleteAll(threadId);
        managedContactManager.delete(threadId);
        return ResponseEntity.noContent().build();
    }

    public record ClassificationView(String key, String value, String createdAt) {
        static ClassificationView of(LinkedinContactClassification c) {
            return new ClassificationView(c.getKey(), c.getValue(), c.getCreatedAt() == null ? null : c.getCreatedAt().toString());
        }
    }

    /**
     * Candidate-curated {@code key: value} facts about a contact — set manually from the Profile page's
     * LinkedIn Agent "Recent activity" pill, see {@link LinkedinContactClassification}. Replaces the
     * disabled automatic classifier ({@link LinkedinCvIntentClassifierService#ENABLED}) as the intended
     * (still early) source of RAG/context data for future drafting.
     */
    @GetMapping("/api/extension/linkedin-chat/classifications")
    public ResponseEntity<List<ClassificationView>> classifications(@RequestParam String threadId) {
        return ResponseEntity.ok(classificationManager.findByThreadId(threadId).stream().map(ClassificationView::of).toList());
    }

    /** Body {@code {threadId, key, value}} — upserts by {@code (threadId, key)}. */
    @PutMapping("/api/extension/linkedin-chat/classifications")
    public ResponseEntity<ClassificationView> saveClassification(@RequestBody Map<String, String> body) {
        String threadId = body.get("threadId");
        String key = body.get("key");
        if (threadId == null || threadId.isBlank() || key == null || key.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        String value = body.get("value") == null ? "" : body.get("value");
        return ResponseEntity.ok(ClassificationView.of(classificationManager.upsert(threadId, key.trim(), value)));
    }

    @DeleteMapping("/api/extension/linkedin-chat/classifications")
    public ResponseEntity<Void> deleteClassification(@RequestParam String threadId, @RequestParam String key) {
        classificationManager.delete(threadId, key);
        return ResponseEntity.noContent().build();
    }

    public record ReadyDraftView(Long id, String threadId, String threadUrl, String contactName, String folder,
                                  String replyText, boolean confident, String insertedAt,
                                  boolean approvedForSend, String textToSend, boolean sent,
                                  boolean needsAnswer, String interpretation, String status, boolean cancelled) {
        static ReadyDraftView of(LinkedinReadyDraft d) {
            return new ReadyDraftView(d.getId(), d.getThreadId(), d.getThreadUrl(), d.getContactName(), d.getFolder(),
                    d.getReplyText(), d.isConfident(), d.getInsertedAt() == null ? null : d.getInsertedAt().toString(),
                    d.isApprovedForSend(), d.textToSend(), d.isSent(), d.isNeedsAnswer(), d.getInterpretation(),
                    // Mirrors LinkedinChatMessage.status (see LinkedinMessageStatus) so the extension's
                    // "what still needs sending" polls can check one status field instead of a raw boolean.
                    (d.isSent() ? LinkedinMessageStatus.SEND : LinkedinMessageStatus.DRAFT).name(), d.isCancelled());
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
     * from the webapp or the Android LinkedIn Notifications tab — that the extension hasn't clicked Send on
     * yet. Only the extension can actually click LinkedIn's Send button in the browser, so this is a
     * poll rather than a push in that direction.
     */
    @GetMapping("/api/extension/linkedin-chat/ready-drafts/pending-approval")
    public ResponseEntity<List<ReadyDraftView>> pendingApprovalDrafts() {
        return ResponseEntity.ok(readyDraftManager.findPendingApproval().stream().map(ReadyDraftView::of).toList());
    }

    /** The candidate tapped Send — from the webapp or Android's LinkedIn Notifications tab. Body {@code {text?}} carries an edit, if any. */
    @PatchMapping("/api/extension/linkedin-chat/ready-drafts/{id}/approve-send")
    public ResponseEntity<ReadyDraftView> approveSend(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body) {
        String editedText = body == null ? null : body.get("text");
        return readyDraftManager.approveSend(id, editedText)
                .map(d -> ResponseEntity.ok(ReadyDraftView.of(d)))
                .orElse(ResponseEntity.notFound().build());
    }

    /**
     * The candidate answered a {@link LinkedinReadyDraft#isNeedsAnswer()} question from the Android
     * LinkedIn Notifications tab (or the webapp) — body {@code {answer: "..."}}. Re-enqueues the
     * original scraped transcript through the normal drafting pipeline with the candidate's answer as
     * {@code candidateAnswer} (always confident, same phrasing-only path the side panel's own
     * proposed-answer box uses), which resolves this same row into a normal ready-to-send draft once
     * the LLM call finishes — durable/async like every other LLM call here, nothing to poll from this
     * endpoint's response.
     */
    @PatchMapping("/api/extension/linkedin-chat/ready-drafts/{id}/answer")
    public ResponseEntity<Map<String, String>> answerLinkedinQuestion(@PathVariable Long id, @RequestBody Map<String, String> body) {
        String answer = body.get("answer");
        if (answer == null || answer.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        LinkedinReadyDraft question = readyDraftManager.findById(id).filter(LinkedinReadyDraft::isNeedsAnswer).orElse(null);
        if (question == null || question.getMessagesJson() == null) {
            return ResponseEntity.notFound().build();
        }
        List<Map<String, String>> messages;
        try {
            messages = objectMapper.readValue(question.getMessagesJson(), new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, String>>>() {});
        } catch (Exception e) {
            return ResponseEntity.unprocessableEntity().build();
        }
        String requestId = linkedinChatReplyService.enqueue(messages, null, answer, question.getContactName(),
                question.getThreadId(), question.getThreadUrl(), question.getFolder(), false, id,
                "backend:ExtensionApiController#answerLinkedinQuestion (candidate answered a pending question from Android/webapp)");
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", requestId));
    }

    /** The extension has an approved draft to send but no LinkedIn messaging tab is open (it never opens one itself) — surfaces a "please open LinkedIn" prompt to the webapp/Android agent status. */
    @PostMapping("/api/extension/linkedin-chat/needs-tab")
    public ResponseEntity<Void> needsLinkedinTab() {
        agentStatusService.publish("error", null, null, "No LinkedIn messaging tab is open in Chrome. Open https://www.linkedin.com/messaging/ so the approved message can be sent.");
        return ResponseEntity.noContent().build();
    }

    /** The extension actually clicked LinkedIn's Send button for this draft — closes the loop back to the webapp/Android. */
    @PatchMapping("/api/extension/linkedin-chat/ready-drafts/{id}/mark-sent")
    public ResponseEntity<ReadyDraftView> markSent(@PathVariable Long id) {
        return readyDraftManager.markSent(id)
                .map(d -> {
                    botLogManager.markSentByReadyDraftId(d.getId(), d.textToSend());
                    chatMessageManager.markSent(d.getId());
                    agentStatusService.publish("sent", d.getThreadId(), d.getContactName(), d.textToSend());
                    return ResponseEntity.ok(ReadyDraftView.of(d));
                })
                .orElse(ResponseEntity.notFound().build());
    }

    /**
     * The candidate marked (or un-marked) this draft "don't send it" — from the webapp's Profile page
     * "Recent activity" chat view or Android's LinkedIn Notifications tab. Body {@code {cancelled: true|false}}.
     * A no-op if the draft already sent (see {@link LinkedinReadyDraft#setCancelled}). The extension's
     * approve/send poll already excludes a cancelled row server-side ({@link LinkedinReadyDraftManager#findPendingApproval()});
     * {@code background.js#processLinkedinAutoSend} additionally polls {@link #cancelledDraftIds()} each
     * tick to catch a draft it already auto-inserted locally before this call landed.
     */
    @PatchMapping("/api/extension/linkedin-chat/ready-drafts/{id}/cancel")
    public ResponseEntity<ReadyDraftView> cancelDraft(@PathVariable Long id, @RequestBody Map<String, Boolean> body) {
        boolean cancelled = Boolean.TRUE.equals(body.get("cancelled"));
        return readyDraftManager.setCancelled(id, cancelled)
                .map(d -> ResponseEntity.ok(ReadyDraftView.of(d)))
                .orElse(ResponseEntity.notFound().build());
    }

    /** Small, cheap poll target for {@code background.js#processLinkedinAutoSend} — see {@link LinkedinReadyDraftManager#findCancelledIds()}. */
    @GetMapping("/api/extension/linkedin-chat/ready-drafts/cancelled-ids")
    public ResponseEntity<List<Long>> cancelledDraftIds() {
        return ResponseEntity.ok(readyDraftManager.findCancelledIds());
    }

    /**
     * Live feed for the {@code /profile} page's LinkedIn Agent tab — one {@code agent-status} SSE
     * event per {@link LinkedinChatReplyService#runGenerate} stage (started/drafted/needs-input/
     * sent/error), see {@link LinkedinAgentStatusService}. Transient only; on load the panel backfills
     * with {@link #botLogs} for anything that happened before the tab was open.
     */
    @GetMapping(path = "/api/extension/linkedin-chat/agent-stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter agentStream() {
        return agentStatusService.subscribe();
    }

    public record BotLogView(Long id, String threadId, String threadUrl, String contactName, String folder,
                              String instructions, String candidateAnswer, String requestTranscript, String prompt,
                              String llmResponse, String reply, boolean confident, String interpretation,
                              String insertedAt, Long readyDraftId, boolean sent, String sentAt, String sentText) {
        static BotLogView of(LinkedinBotLog l) {
            return new BotLogView(l.getId(), l.getThreadId(), l.getThreadUrl(), l.getContactName(), l.getFolder(),
                    l.getInstructions(), l.getCandidateAnswer(), l.getRequestTranscript(), l.getPrompt(),
                    l.getLlmResponse(), l.getReply(), l.isConfident(), l.getInterpretation(),
                    l.getInsertedAt() == null ? null : l.getInsertedAt().toString(), l.getReadyDraftId(), l.isSent(),
                    l.getSentAt() == null ? null : l.getSentAt().toString(), l.getSentText());
        }
    }

    /**
     * Debug/audit view of every reply the LinkedIn AI assistant has drafted — prompt, raw LLM
     * response, confident/interpretation verdict, and (once closed) what was actually sent. Newest
     * first, capped at {@code limit} (default 100, max 500). Not surfaced in any UI; queried directly.
     */
    @GetMapping("/api/extension/linkedin-chat/bot-logs")
    public ResponseEntity<List<BotLogView>> botLogs(@RequestParam(defaultValue = "100") int limit) {
        return ResponseEntity.ok(botLogManager.findRecent(limit).stream().map(BotLogView::of).toList());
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
                        if (r.result().containsKey("readyDraftId")) {
                            resp.put("draftId", r.result().get("readyDraftId"));
                        }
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
        int managedAutoSendDelaySeconds = jsPropertyManager.findById(LinkedinChatReplyService.MANAGED_AUTO_SEND_DELAY_SECONDS_KEY)
                .map(JsProperty::getValue)
                .flatMap(this::parsePositiveInt)
                .orElse(LinkedinChatReplyService.DEFAULT_MANAGED_AUTO_SEND_DELAY_SECONDS);
        return ResponseEntity.ok(Map.of(
                "timeoutSeconds", timeoutSeconds,
                "autoAnswerEnabled", autoAnswerEnabled,
                "managedAutoSendDelaySeconds", managedAutoSendDelaySeconds
        ));
    }

    /**
     * Dedicated setter for {@link LinkedinChatReplyService#MANAGED_AUTO_SEND_DELAY_SECONDS_KEY} — kept
     * separate from the combined webapp settings PUT ({@code CvController#saveLinkedinChatSettings})
     * so {@code /profile}'s "LinkedIn Agent" tab can save this one field without having to round-trip
     * every other LinkedIn Chat Reply setting, same precedent as {@link #saveLinkedinCheckInterval}.
     */
    @PutMapping("/api/extension/linkedin-chat/managed-auto-send-delay")
    public ResponseEntity<Void> saveLinkedinManagedAutoSendDelay(@RequestBody Map<String, Object> body) {
        Optional<Integer> seconds = parsePositiveInt(String.valueOf(body.get("seconds")));
        if (seconds.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        jsPropertyManager.save(new JsProperty(LinkedinChatReplyService.MANAGED_AUTO_SEND_DELAY_SECONDS_KEY, String.valueOf(seconds.get())));
        return ResponseEntity.noContent().build();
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

    /**
     * Durably records one thing the goal-directed Browser Agent could not do this run (lost the tab,
     * a step request failed, hit the step cap) — {@code background.js}'s {@code AgentRun} calls this,
     * fire-and-forget, with the exact same {@code message} it just pushed onto the side panel's own
     * (transient, panel-only) history list, so the reason survives the panel closing or a restart.
     * See {@link BrowserAgentLog}'s Javadoc.
     */
    @PostMapping("/api/extension/agent/log")
    public ResponseEntity<Void> agentLog(@RequestBody Map<String, String> body) {
        String message = body.get("message");
        if (message == null || message.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        browserAgentLogManager.create(body.get("goal"), body.get("url"), message);
        return ResponseEntity.noContent().build();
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
    public ResponseEntity<ExtensionDebugCommandService.PendingCommand> nextDebugCommand(
            @RequestParam(name = "tabs", required = false) Integer activeTabs) {
        return debugCommandService.pollNext(activeTabs)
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

    /**
     * Durable, push-delivered counterpart to the debug bridge above — backs the {@code chat_send_message}
     * MCP tool ({@link ChatControlBridgeService}). The side panel opens this once on load and keeps it
     * open for as long as the panel is (same lifetime as the debug poll loop, just event-driven instead
     * of polled): each {@code command} SSE event is one durably-persisted {@link ChatControlCommand} the
     * panel should claim ({@link #claimChatControlCommand}) and execute against whichever LinkedIn tab
     * matches its {@code threadId}.
     */
    @GetMapping(path = "/api/extension/chat-control/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatControlStream() {
        return chatControlBridgeService.subscribe();
    }

    /**
     * Catch-up list for a side panel that just (re)connected — any command still {@code PENDING} was
     * broadcast at some point but never claimed (the panel wasn't open/listening yet, or was mid-reconnect),
     * so this is the panel's chance to pick it up anyway instead of leaving the MCP tool call to time out.
     */
    @GetMapping("/api/extension/chat-control/pending")
    public ResponseEntity<List<Map<String, Object>>> pendingChatControlCommands() {
        List<Map<String, Object>> views = chatControlBridgeService.pendingCatchup().stream()
                .map(c -> {
                    Map<String, Object> view = new HashMap<>();
                    view.put("id", c.getId());
                    view.put("type", c.getType());
                    view.put("threadId", c.getThreadId());
                    try {
                        view.put("payload", objectMapper.readValue(c.getPayloadJson(), Map.class));
                    } catch (Exception e) {
                        view.put("payload", Map.of());
                    }
                    return view;
                })
                .toList();
        return ResponseEntity.ok(views);
    }

    /** Atomic claim so at most one open side panel (a candidate can have several, one per window) ever executes a given command — see {@link ChatControlBridgeService#claim}. */
    @PostMapping("/api/extension/chat-control/claim/{id}")
    public ResponseEntity<Void> claimChatControlCommand(@PathVariable Long id) {
        return chatControlBridgeService.claim(id)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    /** Reports a chat-control command's result back, completing the MCP tool call blocked on {@link ChatControlBridgeService#dispatchAndWait}. */
    @PostMapping("/api/extension/chat-control/result/{id}")
    public ResponseEntity<Void> completeChatControlCommand(@PathVariable Long id, @RequestBody Map<String, Object> result) {
        boolean error = Boolean.TRUE.equals(result.get("error")) || result.get("errorMessage") != null;
        return chatControlBridgeService.complete(id, result, error)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }

    /**
     * Ingests a raw batch of Facebook group posts scraped by {@code content.js#scrapeFacebookPosts} —
     * backs the side panel's "Facebook Groups" panel. Body {@code {posts: [{externalPostId, groupName,
     * groupUrl, author, authorUrl, text, postUrl, postedAtText}]}}. Storage is a straight pass-through
     * to {@link FacebookPostManager}; every genuinely new post then gets queued for background
     * relevance scoring ({@link FacebookPostRelevanceService#enqueueIfEligible}) and summarizing
     * ({@link FacebookPostSummaryService#enqueueIfEligible}) — no user click required, see
     * {@code ARCHITECTURE_WEBAPP.md}.
     */
    @PostMapping("/api/extension/facebook/posts")
    public ResponseEntity<Map<String, Integer>> ingestFacebookPosts(@RequestBody Map<String, Object> body) {
        Object rawPosts = body.get("posts");
        if (!(rawPosts instanceof List<?> rawList) || rawList.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        List<Map<String, String>> posts = new ArrayList<>();
        for (Object o : rawList) {
            if (!(o instanceof Map<?, ?> m)) continue;
            Map<String, String> post = new HashMap<>();
            for (String key : List.of("externalPostId", "groupName", "groupUrl", "author", "authorUrl", "text", "postUrl", "postedAtText")) {
                Object value = m.get(key);
                if (value != null) post.put(key, String.valueOf(value));
            }
            posts.add(post);
        }
        FacebookPostManager.IngestResult result = facebookPostManager.ingest(posts);
        result.newPostIds().forEach(id -> {
            facebookPostRelevanceService.enqueueIfEligible(id);
            facebookPostSummaryService.enqueueIfEligible(id);
        });
        return ResponseEntity.ok(Map.of("ingested", result.ingested(), "skipped", result.skipped()));
    }

    public record FacebookPostView(Long id, String externalPostId, String groupName, String groupUrl,
                                    String author, String authorUrl, String text, String postUrl,
                                    String postedAtText, String scrapedAt) {
        static FacebookPostView of(FacebookPost p) {
            return new FacebookPostView(p.getId(), p.getExternalPostId(), p.getGroupName(), p.getGroupUrl(),
                    p.getAuthor(), p.getAuthorUrl(), p.getText(), p.getPostUrl(), p.getPostedAtText(),
                    p.getScrapedAt() == null ? null : p.getScrapedAt().toString());
        }
    }

    /** Posts collected within the last {@code hours} (default 24), most recently scraped first. */
    @GetMapping("/api/extension/facebook/posts")
    public ResponseEntity<List<FacebookPostView>> recentFacebookPosts(@RequestParam(defaultValue = "24") int hours) {
        return ResponseEntity.ok(facebookPostManager.findRecent(hours).stream().map(FacebookPostView::of).toList());
    }

    /** The {@code /fbgroups} page's "За последние, ч" window — read fresh by {@code background.js}/{@code sidepanel.js} before every scrape so the extension only keeps/ingests posts as recent as the webapp is currently configured to show, instead of everything found on the page. */
    @GetMapping("/api/extension/facebook/max-age-hours")
    public ResponseEntity<Map<String, Integer>> facebookMaxAgeHours() {
        int hours = jsPropertyManager.findById(FacebookPostManager.MAX_AGE_HOURS_KEY)
                .map(JsProperty::getValue).map(Integer::parseInt).orElse(FacebookPostManager.DEFAULT_MAX_AGE_HOURS);
        return ResponseEntity.ok(Map.of("hours", hours));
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
