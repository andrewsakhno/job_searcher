package com.jobsearcher.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.LinkedinBotLogManager;
import com.jobsearcher.manager.LinkedinChatMessageManager;
import com.jobsearcher.manager.LinkedinManagedContactManager;
import com.jobsearcher.manager.LinkedinReadyDraftManager;
import com.jobsearcher.manager.LinkedinReplyRuleManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.LinkedinBotLog;
import com.jobsearcher.model.LinkedinReadyDraft;
import com.jobsearcher.model.LinkedinReplyRule;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LLMGeminiEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Drafts a suggested reply to a LinkedIn messaging conversation for the Chrome extension's side
 * panel: the candidate is chatting live with a recruiter, the content script scrapes the currently
 * visible thread, and this service turns that transcript plus the candidate's master CV
 * ({@link CoverLetterGenerationService#PROFILE_TEXT_KEY}) into one drafted reply. Structural sibling
 * of {@link CoverLetterGenerationService}'s manual path — stateless, no persistence, the poll result
 * carries the drafted text directly — but the "vacancy description" slot is replaced by the LinkedIn
 * conversation transcript, which is exactly as untrusted (scraped from a third-party page) as a
 * scraped job posting, so it goes through the same {@link PromptSafety} wrapping.
 *
 * <p>Rides {@link RateLimiterService.RequestType#LINKEDIN_CHAT_REPLY} on the interactive lane (see
 * {@link RateLimiterService#laneFor}) since the candidate is actively waiting on a reply mid-chat,
 * not queued behind a batch backlog.
 */
@Service
public class LinkedinChatReplyService {

    private static final Logger log = LoggerFactory.getLogger(LinkedinChatReplyService.class);

    public static final String PROMPT_KEY = "linkedin_chat_reply_prompt";

    /** Per-request-type model override — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. */
    public static final String MODEL_OVERRIDE_KEY = "linkedin_chat_reply_model_override";

    /**
     * "Use only paid model" toggle on `/llm-config`'s Model override card, LINKEDIN_CHAT_REPLY tab.
     * When on, {@link #runGenerate} forces the GEMINI cascade to start (and step down) within the paid
     * tier only, via {@link com.jobsearcher.service.llm.LLMGeminiEngine#paidOnlyStartModel}, instead of
     * the normal free-key-first cascade. Resolved and fixed into the queue payload at enqueue time, same
     * as {@link #MODEL_OVERRIDE_KEY}. No effect on OLLAMA (no free/paid tiers).
     */
    public static final String PAID_ONLY_KEY = "linkedin_chat_reply_paid_only";

    /**
     * Model override for the "rephrase known response policies" pass — {@code "PROVIDER|MODEL"}
     * composite, same {@code /api/llm-config/model-override/{type}} mechanism as {@link #MODEL_OVERRIDE_KEY}
     * (see {@code LlmConfigController.MODEL_OVERRIDE_KEYS}), but for
     * {@code RateLimiterService.RequestType.LINKEDIN_CHAT_REPLY_REPHRASE} — a distinct request type so
     * the rephrase pass can be pinned to a different (typically local Ollama) model than the main reply
     * draft without affecting it. Blank (the default) falls back to the same engine/model already
     * resolved for the draft call, exactly like {@link #MODEL_OVERRIDE_KEY} falls back to the active
     * provider's normal cascade. Configured on {@code /prompts}' "known response policies" card, not
     * {@code /llm-config}, since it's scoped to this one sub-feature.
     */
    public static final String REPHRASE_MODEL_OVERRIDE_KEY = "linkedin_chat_reply_rephrase_model_override";

    /** How often (minutes) the extension's background periodic check scans the LinkedIn messaging inbox for unread conversations — set from the side panel, read by {@code background.js}. */
    public static final String CHECK_INTERVAL_KEY = "linkedin_check_interval_minutes";
    public static final int DEFAULT_CHECK_INTERVAL_MINUTES = 15;

    /**
     * Grace period (seconds) between {@code background.js} inserting a confident Auto-Check draft into
     * the compose box and, if {@link #AUTO_ANSWER_ENABLED_KEY} is on, clicking Send for the candidate —
     * set on {@code /prompts}' "LinkedIn Chat Reply" tab, read by the extension via
     * {@code ExtensionApiController#linkedinAutoSendSettings}. Checked on the existing 1-minute
     * {@code linkedinDraftPoll} alarm tick rather than a per-draft timer, so it survives the service
     * worker being suspended between ticks.
     */
    public static final String AUTO_SEND_TIMEOUT_KEY = "linkedin_auto_send_timeout_seconds";
    public static final int DEFAULT_AUTO_SEND_TIMEOUT_SECONDS = 30;

    /** Off by default: Auto-Check only inserts drafts, never sends. When on, a confident draft left untouched for {@link #AUTO_SEND_TIMEOUT_KEY} seconds is sent automatically. */
    public static final String AUTO_ANSWER_ENABLED_KEY = "linkedin_auto_answer_enabled";

    /**
     * How many hours a {@link com.jobsearcher.model.LinkedinManagedContact} stays "live" (auto-continuation
     * armed, Start button hidden) after the last message either side sent in that thread — see
     * {@link com.jobsearcher.manager.LinkedinManagedContactManager#isManaged}. The row itself is never
     * removed from {@code linkedin_managed_contacts} once past this window; only the automation gate flips
     * back off, so the candidate has to hit Start again to re-arm it (which also resets the clock).
     */
    public static final String MANAGED_STALE_HOURS_KEY = "linkedin_managed_stale_hours";
    public static final int DEFAULT_MANAGED_STALE_HOURS = 24;

    /**
     * Grace period (seconds) between {@code background.js} inserting a background-driven
     * ({@code managedAutoSend}) reply — from {@code checkManagedContinuation}/{@code checkCurrentUserConversation},
     * not the Start-button flow — into the compose box and clicking Send, unless the candidate cancels
     * it first. Edited on {@code /profile}'s "LinkedIn Agent" tab, read fresh by the extension via
     * {@code ExtensionApiController#linkedinAutoSendSettings} on every {@code linkedinDraftPoll} tick.
     */
    public static final String MANAGED_AUTO_SEND_DELAY_SECONDS_KEY = "linkedin_managed_auto_send_delay_seconds";
    public static final int DEFAULT_MANAGED_AUTO_SEND_DELAY_SECONDS = 60;

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final RateLimiterService rateLimiterService;
    private final JsPropertyManager jsPropertyManager;
    private final ModelOverrideManager modelOverrideManager;
    private final DefaultValuesConfig defaultValuesConfig;
    private final LinkedinReplyRuleManager replyRuleManager;
    private final LinkedinReadyDraftManager readyDraftManager;
    private final LinkedinBotLogManager botLogManager;
    private final LinkedinManagedContactManager managedContactManager;
    private final LinkedinChatMessageManager chatMessageManager;
    private final PushNotificationService pushNotificationService;
    private final LinkedinAgentStatusService agentStatusService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public LinkedinChatReplyService(RateLimiterService rateLimiterService,
                                     JsPropertyManager jsPropertyManager,
                                     ModelOverrideManager modelOverrideManager,
                                     DefaultValuesConfig defaultValuesConfig,
                                     LinkedinReplyRuleManager replyRuleManager,
                                     LinkedinReadyDraftManager readyDraftManager,
                                     LinkedinBotLogManager botLogManager,
                                     LinkedinManagedContactManager managedContactManager,
                                     LinkedinChatMessageManager chatMessageManager,
                                     PushNotificationService pushNotificationService,
                                     LinkedinAgentStatusService agentStatusService) {
        this.rateLimiterService = rateLimiterService;
        this.jsPropertyManager = jsPropertyManager;
        this.modelOverrideManager = modelOverrideManager;
        this.defaultValuesConfig = defaultValuesConfig;
        this.replyRuleManager = replyRuleManager;
        this.readyDraftManager = readyDraftManager;
        this.botLogManager = botLogManager;
        this.managedContactManager = managedContactManager;
        this.chatMessageManager = chatMessageManager;
        this.pushNotificationService = pushNotificationService;
        this.agentStatusService = agentStatusService;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.LINKEDIN_CHAT_REPLY, this::runGenerate);
    }

    /**
     * Enqueues a reply draft for the given conversation ({@code sender} {@code "them"}/{@code "me"}
     * per message, oldest first) and optional free-text steering ("keep it short", "decline
     * politely", ...), with no conversation-partner name to tag the queue row with (see the
     * 4-argument overload). The poll result carries {@code {"reply": "...", "confident": true|false}}
     * directly, nothing is persisted.
     */
    public String enqueue(List<Map<String, String>> messages, String instructions) {
        return enqueue(messages, instructions, null, null);
    }

    /**
     * Same as {@link #enqueue(List, String)}, but when {@code candidateAnswer} is given the model is
     * no longer asked to decide WHAT to say — the candidate already told it, in their own words and
     * possibly a different language than the conversation (the Chrome extension's Browser Agent panel
     * uses this for its "leave the goal empty" flow: try to answer confidently on the master CV alone
     * first, and only fall back to asking the candidate for the actual content when it can't). The
     * model's only job here is to phrase that content into one natural next reply.
     */
    public String enqueue(List<Map<String, String>> messages, String instructions, String candidateAnswer) {
        return enqueue(messages, instructions, candidateAnswer, null);
    }

    /**
     * Same as {@link #enqueue(List, String, String)}, plus {@code name} — the conversation partner,
     * best-effort scraped by the content script, may be null/blank. Not used for drafting: it's
     * stashed under the queue row's {@code jobId} (see {@link RateLimiterService#enqueuePersisted}),
     * the only field {@code /llm-config}'s queue view already renders per row, so a LINKEDIN_CHAT_REPLY
     * entry reads as e.g. "Jane Recruiter" instead of anonymous while it's in flight.
     */
    public String enqueue(List<Map<String, String>> messages, String instructions, String candidateAnswer, String name) {
        return enqueue(messages, instructions, candidateAnswer, name, null, null, null);
    }

    /**
     * Same as {@link #enqueue(List, String, String, String)}, plus the LinkedIn thread identity
     * ({@code threadId} parsed by the extension from the conversation URL, {@code threadUrl}, and
     * which inbox {@code folder} it was found in) — not used for drafting either, but needed so a
     * confident result can be persisted as a {@link LinkedinReadyDraft} (see {@link #runGenerate})
     * that the Android app's LinkedIn Notifications tab and a later extension "approve send" poll can both
     * identify back to the right open conversation.
     */
    public String enqueue(List<Map<String, String>> messages, String instructions, String candidateAnswer, String name,
                           String threadId, String threadUrl, String folder) {
        return enqueue(messages, instructions, candidateAnswer, name, threadId, threadUrl, folder, false, null, "unspecified");
    }

    /**
     * Same as {@link #enqueue(List, String, String, String, String, String, String)}, plus two flags
     * only the backend itself sets (never the extension's own {@code /reply} body beyond {@code
     * liveAnswerBox}):
     * <ul>
     * <li>{@code liveAnswerBox} — true only for the Chrome extension's manual Start/Suggest-reply and
     * proposed-answer-submit calls ({@code sidepanel.js#draftLinkedinReply}), where the side panel is
     * known to be open and already renders a {@code confident=false} result live via its own proposed-
     * answer box. Every other caller — the managed-continuation and current-user background watches
     * ({@code background.js#checkManagedContinuation}/{@code checkCurrentUserConversation}), which fire
     * whenever a tracked tab is merely open/focused with no guarantee anyone is actually looking at the
     * side panel, and the Auto-Check inbox scan, which runs with nobody expected at the laptop at all —
     * has no live UI watching for this specific result. When a {@code liveAnswerBox=false} (or absent)
     * call comes back {@code confident=false}, {@link #doRunGenerate} records a {@link LinkedinReadyDraft}
     * question (see {@link LinkedinReadyDraft#isNeedsAnswer()}) and pushes to Android instead of relying
     * solely on {@link LinkedinAgentStatusService}'s SSE broadcast, which drops silently if nobody's
     * subscribed at that exact moment.</li>
     * <li>{@code resolvesDraftId} — set only by the Android/webapp "answer a question" endpoint
     * (see {@link com.jobsearcher.web.ExtensionApiController}), re-drafting with the candidate's own
     * answer as {@code candidateAnswer} (always confident). Tells {@link #recordReadyDraftAndNotify}
     * to resolve that existing question row in place instead of creating a new draft row.</li>
     * </ul>
     * Plus {@code source} — which application layer triggered this draft and why (e.g. the
     * extension's managed-continuation watch, the current-user watch, the Auto-Check inbox scan, a
     * manual Start/Suggest-reply click, or the Android/webapp "answer a question" endpoint). Purely
     * diagnostic: logged by {@link RateLimiterService#enqueuePersisted} to explain why the LLM queue
     * is busy, never used for drafting.
     */
    public String enqueue(List<Map<String, String>> messages, String instructions, String candidateAnswer, String name,
                           String threadId, String threadUrl, String folder, boolean liveAnswerBox, Long resolvesDraftId,
                           String source) {
        Map<String, String> payload = new HashMap<>();
        try {
            payload.put("messages", objectMapper.writeValueAsString(messages));
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not serialize conversation messages", e);
        }
        if (instructions != null && !instructions.isBlank()) {
            payload.put("instructions", instructions);
        }
        if (candidateAnswer != null && !candidateAnswer.isBlank()) {
            payload.put("candidateAnswer", candidateAnswer);
        }
        if (name != null && !name.isBlank()) {
            payload.put("jobId", name);
            payload.put("contactName", name);
        }
        if (threadId != null && !threadId.isBlank()) {
            payload.put("threadId", threadId);
        }
        if (threadUrl != null && !threadUrl.isBlank()) {
            payload.put("threadUrl", threadUrl);
        }
        if (folder != null && !folder.isBlank()) {
            payload.put("folder", folder);
        }
        if (liveAnswerBox) {
            payload.put("liveAnswerBox", "true");
        }
        if (resolvesDraftId != null) {
            payload.put("resolvesDraftId", String.valueOf(resolvesDraftId));
        }
        payload.put("source", source == null || source.isBlank() ? "unspecified" : source);
        agentStatusService.publish("started", threadId, name, "New message — drafting reply");
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        if (jsPropertyManager.findById(PAID_ONLY_KEY).map(JsProperty::getValue).map(Boolean::parseBoolean).orElse(false)) {
            payload.put("paidOnly", "true");
        }
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.LINKEDIN_CHAT_REPLY, payload);
    }

    private Map<String, Object> runGenerate(Map<String, String> payload) throws Exception {
        try {
            return doRunGenerate(payload);
        } catch (Exception e) {
            agentStatusService.publish("error", payload.get("threadId"), payload.get("contactName"), e.getMessage());
            throw e;
        }
    }

    private Map<String, Object> doRunGenerate(Map<String, String> payload) throws Exception {
        // Durable, server-side dedup: runs here (inside the one-at-a-time interactive-lane worker,
        // not at enqueue time) so it also closes the race between two near-simultaneous watches (a tab
        // focus event and the 1-minute backstop, say) each enqueuing their own request for the same
        // unanswered message — whichever reaches the front of the FIFO second sees the first one's
        // already-persisted LinkedinReadyDraft row and skips, rather than burning a second LLM call and
        // risking two live drafts for one contact. Skipped when resolvesDraftId is set: that call is
        // itself resolving the one outstanding row this check would otherwise find, so it must go
        // through to the real generation instead of short-circuiting into returning itself unchanged.
        String threadId = payload.get("threadId");
        if (threadId != null && !threadId.isBlank() && payload.get("resolvesDraftId") == null) {
            Optional<LinkedinReadyDraft> outstanding = readyDraftManager.findOutstanding(threadId);
            if (outstanding.isPresent()) {
                LinkedinReadyDraft draft = outstanding.get();
                log.info("LinkedIn chat reply: skipping generation for threadId={} — an outstanding draft/question already exists (id={})",
                        threadId, draft.getId());
                agentStatusService.publish(draft.isNeedsAnswer() ? "needs-input" : "drafted", threadId, payload.get("contactName"),
                        draft.isNeedsAnswer() ? String.valueOf(draft.getInterpretation()) : String.valueOf(draft.getReplyText()));
                Map<String, Object> result = new HashMap<>();
                result.put("reply", draft.getReplyText() == null ? "" : draft.getReplyText());
                result.put("confident", draft.isConfident());
                result.put("readyDraftId", draft.getId());
                if (draft.isNeedsAnswer()) {
                    result.put("interpretation", draft.getInterpretation());
                }
                return result;
            }
        }
        String masterCv = jsPropertyManager.findById(CoverLetterGenerationService.PROFILE_TEXT_KEY)
                .map(JsProperty::getValue).orElse("");
        if (masterCv.isBlank()) {
            throw new IllegalStateException("Master CV on /profile is empty — import or paste it first");
        }
        List<Map<String, String>> messages = objectMapper.readValue(payload.getOrDefault("messages", "[]"),
                new TypeReference<List<Map<String, String>>>() {});
        if (messages.isEmpty()) {
            throw new IllegalStateException("Conversation is empty — nothing to reply to");
        }
        // The extension's best-effort DOM scrape (activeLinkedInConversationName()) can legitimately come
        // back blank on a managed-continuation check — fall back to the name captured at the thread's
        // first Start click so the webapp's LinkedIn Agent log doesn't lose the contact's identity.
        String scrapedContactName = payload.get("contactName");
        if (scrapedContactName == null || scrapedContactName.isBlank()) {
            managedContactManager.findContactName(payload.get("threadId")).ifPresent(name -> payload.put("contactName", name));
        }

        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String model = payload.getOrDefault("llmModel", "");
        if ("true".equals(payload.get("paidOnly")) && engine instanceof LLMGeminiEngine geminiEngine) {
            model = geminiEngine.paidOnlyStartModel(model);
        }
        if (!engine.isConfigured()) {
            throw new IllegalStateException(engine.getProviderId() + " is not configured on /llm-config");
        }

        List<LinkedinReplyRule> replyRules = replyRuleManager.findAll();
        Map<Long, String> rephrasedGuidance = rephraseGuidance(replyRules, engine, model);

        String candidateAnswer = payload.get("candidateAnswer");
        String fullPrompt = buildPrompt(masterCv, messages, payload.get("instructions"), candidateAnswer, replyRules, rephrasedGuidance);
        log.info("LinkedIn chat reply: LLM request ({} chars, {} messages):\n{}", fullPrompt.length(), messages.size(), fullPrompt);
        String response = engine.submitFrom(fullPrompt, model);
        log.info("LinkedIn chat reply: LLM response ({} chars):\n{}", response.length(), response);

        // Mutable copy — parseReply's Map.of(...) branches are immutable, but recordReadyDraftAndNotify
        // below writes readyDraftId back into this same map once the draft row exists, so the polling
        // response the extension reads actually carries it.
        Map<String, Object> parsed = new HashMap<>(parseReply(response, candidateAnswer != null && !candidateAnswer.isBlank()));
        LinkedinBotLog botLog = botLogManager.create(payload, fullPrompt, response,
                String.valueOf(parsed.getOrDefault("reply", "")), Boolean.TRUE.equals(parsed.get("confident")),
                parsed.get("interpretation") == null ? null : String.valueOf(parsed.get("interpretation")));
        boolean confident = Boolean.TRUE.equals(parsed.get("confident"));
        agentStatusService.publish(confident ? "drafted" : "needs-input", payload.get("threadId"), payload.get("contactName"),
                confident ? String.valueOf(parsed.getOrDefault("reply", "")) : String.valueOf(parsed.getOrDefault("interpretation", "")));
        if (!confident && !"true".equals(payload.get("liveAnswerBox"))) {
            recordPendingQuestion(payload, parsed, botLog.getId());
        } else {
            recordReadyDraftAndNotify(payload, parsed, botLog.getId());
        }
        return parsed;
    }

    /**
     * The model finished answering — the server-observable moment matching "as soon as the model
     * answered" (the extension only inserts the text into the compose box a few seconds later, once
     * its own poll picks this up). Only a confident, non-blank reply is worth surfacing on the phone:
     * a {@code confident=false} result is just an {@code interpretation} for the side panel to show,
     * not a sendable draft.
     */
    private void recordReadyDraftAndNotify(Map<String, String> payload, Map<String, Object> parsed, Long botLogId) {
        boolean confident = Boolean.TRUE.equals(parsed.get("confident"));
        Object replyObj = parsed.get("reply");
        String reply = replyObj == null ? "" : String.valueOf(replyObj);
        if (!confident || reply.isBlank()) {
            return;
        }
        try {
            String resolvesDraftId = payload.get("resolvesDraftId");
            LinkedinReadyDraft draft;
            if (resolvesDraftId != null) {
                Long questionId = Long.valueOf(resolvesDraftId);
                // Captured before resolving: resolveQuestion() nulls out interpretation as part of the
                // question -> draft state change, so it has to be read from the still-a-question row.
                String situation = readyDraftManager.findById(questionId)
                        .map(LinkedinReadyDraft::getInterpretation).orElse(null);
                // The candidate-answer path (see #answer on ExtensionApiController) resolves the original
                // question row in place — "changes shape" like every other state transition on this row —
                // rather than leaving a stale question behind a brand-new draft.
                draft = readyDraftManager.resolveQuestion(questionId, reply).orElse(null);
                learnReplyRule(situation, payload.get("candidateAnswer"));
            } else {
                draft = readyDraftManager.create(payload.get("threadId"), payload.get("threadUrl"),
                        payload.get("contactName"), payload.get("folder"), reply, true);
            }
            if (draft == null) {
                return; // question already resolved or gone — nothing left to notify about
            }
            parsed.put("readyDraftId", draft.getId());
            botLogManager.linkReadyDraft(botLogId, draft.getId());
            String threadId = payload.get("threadId");
            if (threadId != null && !threadId.isBlank()) {
                chatMessageManager.createDraft(threadId, reply, draft.getId());
            }
            pushNotificationService.notifyLinkedinDraftReady(draft);
        } catch (Exception e) {
            log.error("Failed to record ready LinkedIn draft / send push notification", e);
        }
    }

    /**
     * A previously-asked question (the model's own one-sentence {@code interpretation} of what the
     * recruiter was actually asking) just got answered by the candidate — folding that pair into
     * "known response policies" means the *next* time a similarly-shaped question comes up, the model
     * can answer it straight from {@link #replyRuleManager}'s rules instead of asking again. Best-effort:
     * one rule per resolved question, no dedup against similar existing situations — the candidate can
     * always merge/edit/delete on {@code /prompts}' "LinkedIn Chat Reply" tab, same as a manually-added rule.
     */
    private void learnReplyRule(String situation, String candidateAnswer) {
        if (situation == null || situation.isBlank() || candidateAnswer == null || candidateAnswer.isBlank()) {
            return;
        }
        replyRuleManager.create(situation, candidateAnswer, null);
    }

    /**
     * A caller with no live side panel watching for this specific result (background watches, Auto-
     * Check) came back {@code confident=false} — rather than relying solely on {@link
     * LinkedinAgentStatusService}'s SSE broadcast, which drops silently if nobody's subscribed at that
     * exact moment, persist a {@link LinkedinReadyDraft} question and push it to Android so the
     * candidate can answer from their phone. A blank {@code interpretation} means the model gave
     * nothing actionable to show, so there's nothing worth surfacing.
     */
    private void recordPendingQuestion(Map<String, String> payload, Map<String, Object> parsed, Long botLogId) {
        Object interpretationObj = parsed.get("interpretation");
        String interpretation = interpretationObj == null ? "" : String.valueOf(interpretationObj);
        if (interpretation.isBlank()) {
            return;
        }
        try {
            LinkedinReadyDraft question = readyDraftManager.createQuestion(
                    payload.get("threadId"), payload.get("threadUrl"), payload.get("contactName"),
                    payload.get("folder"), interpretation, payload.get("messages"));
            botLogManager.linkReadyDraft(botLogId, question.getId());
            pushNotificationService.notifyLinkedinQuestionPending(question);
        } catch (Exception e) {
            log.error("Failed to record LinkedIn pending question / send push notification", e);
        }
    }

    private String buildPrompt(String masterCv, List<Map<String, String>> messages, String instructions, String candidateAnswer,
                                List<LinkedinReplyRule> replyRules, Map<Long, String> rephrasedGuidance) {
        String prompt = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getLinkedinChatReplyPrompt());
        StringBuilder transcript = new StringBuilder();
        for (Map<String, String> m : messages) {
            String sender = "me".equals(m.get("sender")) ? "Me" : "Recruiter";
            transcript.append(sender).append(": ").append(nullSafe(m.get("text"))).append("\n");
        }
        StringBuilder sb = new StringBuilder(prompt)
                .append("\n\n").append(PromptSafety.INJECTION_GUARD)
                .append("\n\nMASTER CV:\n").append(masterCv)
                .append("\n\nCONVERSATION SO FAR (oldest first):\n").append(PromptSafety.wrapUntrusted(transcript.toString().trim()));
        appendReplyRules(sb, replyRules, rephrasedGuidance);
        if (instructions != null && !instructions.isBlank()) {
            sb.append("\n\nADDITIONAL STEERING FROM THE CANDIDATE FOR THIS REPLY: ").append(instructions);
        }
        if (candidateAnswer != null && !candidateAnswer.isBlank()) {
            sb.append("\n\nTHE CANDIDATE HAS TOLD YOU EXACTLY WHAT THEY WANT TO SAY NEXT, in their own words and "
                    + "possibly a different language than the conversation: ").append(candidateAnswer)
              .append("\n\nDo not invent additional facts and do not change its meaning — just phrase this into ONE "
                    + "natural next reply message, in the conversation's own language and tone, ready to send as-is. "
                    + "Respond ONLY with valid JSON (no code fences, no commentary) matching exactly this schema: "
                    + "{\"reply\": \"the phrased reply message\", \"confident\": true}");
        } else {
            sb.append("\n\nIf the other person's message is itself vague, open-ended, or under-specified in a way "
                    + "a natural human would simply ask a follow-up question about (e.g. they mention an opportunity "
                    + "without saying if it's remote, name a role without details, use an ambiguous term) — write "
                    + "that clarifying question as the reply, in the conversation's own language and tone, and treat "
                    + "it as confident. Asking a smart follow-up question is itself a complete, appropriate reply and "
                    + "does NOT require the candidate's input. Only fall back to needing the candidate's own input "
                    + "when the other person is asking the CANDIDATE to supply something personal or undecided that "
                    + "only the candidate can know (e.g. availability dates, salary expectations, a yes/no decision, "
                    + "a skill not in the CV) and no clarifying question would resolve it — or when they're asking "
                    + "for something outside a LinkedIn chat reply entirely (e.g. sending an email, filling a form, a "
                    + "phone call)."
                    + "\n\nRespond ONLY with valid JSON (no code fences, no commentary) matching exactly this schema: "
                    + "{\"reply\": \"the drafted reply message (a substantive answer OR a natural clarifying "
                    + "question), ready to send as-is, or an empty string when confident=false\", "
                    + "\"confident\": true|false — true if you can write a substantive answer using facts from the "
                    + "MASTER CV, OR a natural clarifying follow-up question as described above; false only when the "
                    + "candidate's own personal/undecided input is genuinely required and no clarifying question "
                    + "would resolve it, "
                    + "\"interpretation\": \"required when confident=false — one short, plain-language sentence "
                    + "explaining what the other person is actually asking for or wants, so the candidate can decide "
                    + "how to answer without re-reading the whole conversation; omit or leave empty when confident=true\"}");
        }
        return sb.toString();
    }

    /**
     * Folds every candidate-curated {@link LinkedinReplyRule} into one policy list appended to the
     * prompt — each row is a recurring recruiter situation (e.g. "asks for a phone number to keep
     * talking off-platform") paired with how the candidate actually wants it handled, in their own
     * words. The GUIDANCE text used here is the freshly {@link #rephraseGuidance rephrased} version
     * when available ({@code rephrasedGuidance}), falling back to the rule's raw stored guidance
     * otherwise. The model is still told to match a rule by its meaning, not by literal wording (the
     * recruiter will never phrase it exactly like the stored {@code situation}), and to phrase the
     * reply naturally rather than reuse the exact GUIDANCE sentence verbatim, so repeated occurrences
     * of the same situation across different conversations don't read as a copy-pasted canned line. A
     * candidate with no rules saved yet sees no change to the prompt at all.
     */
    private void appendReplyRules(StringBuilder sb, List<LinkedinReplyRule> rules, Map<Long, String> rephrasedGuidance) {
        if (rules.isEmpty()) {
            return;
        }
        sb.append("\n\nKNOWN RESPONSE POLICIES — the candidate has told you in advance how they want certain "
                + "recurring recruiter situations handled. For each entry below, SITUATION describes what the "
                + "recruiter is doing or asking (match it by meaning/intent, not literal wording — the actual "
                + "message will rarely use the same words), and GUIDANCE describes what the candidate wants "
                + "conveyed in that case. If the current message matches a SITUATION, base your reply on that "
                + "GUIDANCE's meaning, but phrase it naturally in your own words — do not repeat the GUIDANCE "
                + "sentence verbatim, so it doesn't read as a canned, copy-pasted line:");
        for (LinkedinReplyRule rule : rules) {
            String guidance = rephrasedGuidance.getOrDefault(rule.getId(), rule.getGuidance());
            sb.append("\n- SITUATION: ").append(rule.getSituation())
              .append(" | GUIDANCE: ").append(guidance);
        }
    }

    /**
     * Dedicated LLM pass that rephrases every {@link LinkedinReplyRule#getGuidance()} into fresh
     * wording in that rule's {@link LinkedinReplyRule#getTone()} before it's folded into the main
     * reply-drafting prompt (see {@link #appendReplyRules}) — run on every draft, so the exact wording
     * offered to the drafting model varies call to call instead of staying fixed to whatever the
     * candidate originally typed in the GUIDANCE box, which is what actually keeps replies from
     * reading as repeated canned lines across conversations.
     *
     * <p>Uses {@link #REPHRASE_MODEL_OVERRIDE_KEY} if set (typically a local Ollama model — cheap and
     * fast enough to run on every draft), otherwise falls back to the same {@code draftEngine}/{@code
     * draftModel} already resolved for the main call. One batched call for all rules rather than one
     * per rule. Returns an empty map (callers fall back to each rule's raw stored guidance) if the
     * rules list is empty, the resolved engine isn't configured, or the call/parse fails for any
     * reason — a rephrase failure must never block drafting the actual reply.
     */
    private Map<Long, String> rephraseGuidance(List<LinkedinReplyRule> rules, LLMAbstractEngine draftEngine, String draftModel) {
        if (rules.isEmpty()) {
            return Map.of();
        }
        try {
            String[] override = RateLimiterService.splitModelOverride(
                    modelOverrideManager.findValueByKey(REPHRASE_MODEL_OVERRIDE_KEY).orElse(""));
            LLMAbstractEngine engine = override[0].isEmpty() ? draftEngine : rateLimiterService.getEngine(LlmProvider.valueOf(override[0]));
            String model = override[0].isEmpty() ? draftModel : override[1];
            if (!engine.isConfigured()) {
                log.warn("LinkedIn chat reply rephrase: {} is not configured, using raw guidance", engine.getProviderId());
                return Map.of();
            }

            StringBuilder prompt = new StringBuilder(
                    "Rephrase each GUIDANCE item below into fresh wording, in the given TONE when one is given, "
                    + "while preserving its exact meaning/intent — do not add, remove, or change any information. "
                    + "Vary the phrasing and word choice each time so it doesn't read as a fixed, repeated canned "
                    + "line. Respond ONLY with a valid JSON array of strings (no code fences, no commentary), "
                    + "exactly " + rules.size() + " item(s), one rephrased GUIDANCE per item, in the same order as "
                    + "the input below.\n\nITEMS:");
            int i = 1;
            for (LinkedinReplyRule rule : rules) {
                prompt.append("\n").append(i++).append(". GUIDANCE: ").append(rule.getGuidance());
                if (rule.getTone() != null && !rule.getTone().isBlank()) {
                    prompt.append(" | TONE: ").append(rule.getTone());
                }
            }

            String response = engine.submitFrom(prompt.toString(), model);
            JsonNode root = objectMapper.readTree(stripCodeFence(response));
            if (!root.isArray() || root.size() != rules.size()) {
                log.warn("LinkedIn chat reply rephrase: expected a {}-item JSON array, got {} — using raw guidance",
                        rules.size(), root.isArray() ? root.size() + " items" : "non-array response");
                return Map.of();
            }
            Map<Long, String> result = new HashMap<>();
            for (int idx = 0; idx < rules.size(); idx++) {
                String rephrased = root.get(idx).asText("").trim();
                if (!rephrased.isEmpty()) {
                    result.put(rules.get(idx).getId(), rephrased);
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("LinkedIn chat reply rephrase: pass failed, using raw guidance: {}", e.getMessage());
            return Map.of();
        }
    }

    /**
     * Parses {@code {"reply": "...", "confident": true|false}}; falls back to the stripped raw
     * response (with {@code confident=false}, since a malformed response is definitionally not a
     * confident answer) if the model didn't return valid JSON, so a malformed reply is still usable
     * rather than discarded. When {@code forcedConfident} is set (the candidate-answer path), the
     * model's own confidence claim is trusted implicitly rather than re-parsed, since it isn't
     * deciding anything in that path — it's just phrasing text the candidate already supplied.
     */
    private Map<String, Object> parseReply(String response, boolean forcedConfident) {
        String stripped = stripCodeFence(response);
        try {
            JsonNode root = objectMapper.readTree(stripped);
            boolean confident = forcedConfident || root.path("confident").asBoolean(false);
            String reply = root.path("reply").asText("");
            if (confident && !reply.isBlank()) {
                return Map.of("reply", reply, "confident", true);
            }
            if (!confident) {
                String interpretation = root.path("interpretation").asText("");
                Map<String, Object> result = new HashMap<>();
                result.put("reply", reply);
                result.put("confident", false);
                result.put("interpretation", interpretation);
                return result;
            }
        } catch (Exception ignored) {
            // Fall through to the raw-text fallback below.
        }
        log.warn("LinkedIn chat reply: response was not valid {{\"reply\":...}} JSON, using raw text");
        return Map.of("reply", stripped, "confident", forcedConfident);
    }

    private String stripCodeFence(String text) {
        Matcher m = CODE_FENCE.matcher(text);
        return m.find() ? m.group(1) : text.trim();
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
