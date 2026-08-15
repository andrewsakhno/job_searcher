package com.jobsearcher.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.LinkedinBotLogManager;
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

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final RateLimiterService rateLimiterService;
    private final JsPropertyManager jsPropertyManager;
    private final ModelOverrideManager modelOverrideManager;
    private final DefaultValuesConfig defaultValuesConfig;
    private final LinkedinReplyRuleManager replyRuleManager;
    private final LinkedinReadyDraftManager readyDraftManager;
    private final LinkedinBotLogManager botLogManager;
    private final LinkedinManagedContactManager managedContactManager;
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
        return enqueue(messages, instructions, candidateAnswer, name, threadId, threadUrl, folder, false, null);
    }

    /**
     * Same as {@link #enqueue(List, String, String, String, String, String, String)}, plus two flags
     * only the backend itself sets (never the extension's own {@code /reply} body beyond {@code
     * unattended}):
     * <ul>
     * <li>{@code unattended} — true only for the Chrome extension's Auto-Check inbox scan
     * ({@code background.js#runLinkedinCheck}), run while the candidate isn't expected to be at the
     * laptop to resolve a low-confidence result live in the side panel's proposed-answer box. When
     * this comes back {@code confident=false}, {@link #doRunGenerate} records a {@link LinkedinReadyDraft}
     * question (see {@link LinkedinReadyDraft#isNeedsAnswer()}) and pushes to Android instead of just
     * dropping the result, which is what happens for every other, attended, caller.</li>
     * <li>{@code resolvesDraftId} — set only by the Android/webapp "answer a question" endpoint
     * (see {@link com.jobsearcher.web.ExtensionApiController}), re-drafting with the candidate's own
     * answer as {@code candidateAnswer} (always confident). Tells {@link #recordReadyDraftAndNotify}
     * to resolve that existing question row in place instead of creating a new draft row.</li>
     * </ul>
     */
    public String enqueue(List<Map<String, String>> messages, String instructions, String candidateAnswer, String name,
                           String threadId, String threadUrl, String folder, boolean unattended, Long resolvesDraftId) {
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
        if (unattended) {
            payload.put("unattended", "true");
        }
        if (resolvesDraftId != null) {
            payload.put("resolvesDraftId", String.valueOf(resolvesDraftId));
        }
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

        String candidateAnswer = payload.get("candidateAnswer");
        String fullPrompt = buildPrompt(masterCv, messages, payload.get("instructions"), candidateAnswer);
        log.info("LinkedIn chat reply: LLM request ({} chars, {} messages):\n{}", fullPrompt.length(), messages.size(), fullPrompt);
        String response = engine.submitFrom(fullPrompt, model);
        log.info("LinkedIn chat reply: LLM response ({} chars):\n{}", response.length(), response);

        Map<String, Object> parsed = parseReply(response, candidateAnswer != null && !candidateAnswer.isBlank());
        LinkedinBotLog botLog = botLogManager.create(payload, fullPrompt, response,
                String.valueOf(parsed.getOrDefault("reply", "")), Boolean.TRUE.equals(parsed.get("confident")),
                parsed.get("interpretation") == null ? null : String.valueOf(parsed.get("interpretation")));
        boolean confident = Boolean.TRUE.equals(parsed.get("confident"));
        agentStatusService.publish(confident ? "drafted" : "needs-input", payload.get("threadId"), payload.get("contactName"),
                confident ? String.valueOf(parsed.getOrDefault("reply", "")) : String.valueOf(parsed.getOrDefault("interpretation", "")));
        if (!confident && "true".equals(payload.get("unattended"))) {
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
            // The candidate-answer path (see #answer on ExtensionApiController) resolves the original
            // question row in place — "changes shape" like every other state transition on this row —
            // rather than leaving a stale question behind a brand-new draft.
            LinkedinReadyDraft draft = resolvesDraftId != null
                    ? readyDraftManager.resolveQuestion(Long.valueOf(resolvesDraftId), reply).orElse(null)
                    : readyDraftManager.create(payload.get("threadId"), payload.get("threadUrl"),
                            payload.get("contactName"), payload.get("folder"), reply, true);
            if (draft == null) {
                return; // question already resolved or gone — nothing left to notify about
            }
            parsed.put("readyDraftId", draft.getId());
            botLogManager.linkReadyDraft(botLogId, draft.getId());
            pushNotificationService.notifyLinkedinDraftReady(draft);
        } catch (Exception e) {
            log.error("Failed to record ready LinkedIn draft / send push notification", e);
        }
    }

    /**
     * The unattended (Auto-Check) path came back {@code confident=false} — rather than silently
     * dropping the result (every other, attended, caller relies on the side panel's own live
     * proposed-answer box instead), persist a {@link LinkedinReadyDraft} question and push it to
     * Android so the candidate can answer from their phone. A blank {@code interpretation} means the
     * model gave nothing actionable to show, so there's nothing worth surfacing.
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

    private String buildPrompt(String masterCv, List<Map<String, String>> messages, String instructions, String candidateAnswer) {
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
        appendReplyRules(sb);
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
     * words. The model is told to match a rule by its meaning, not by literal wording (the recruiter
     * will never phrase it exactly like the stored {@code situation}), and to phrase the reply fresh
     * each time rather than reuse the same sentence verbatim, so repeated occurrences of the same
     * situation across different conversations don't read as a copy-pasted canned line. A candidate
     * with no rules saved yet sees no change to the prompt at all.
     */
    private void appendReplyRules(StringBuilder sb) {
        List<LinkedinReplyRule> rules = replyRuleManager.findAll();
        if (rules.isEmpty()) {
            return;
        }
        sb.append("\n\nKNOWN RESPONSE POLICIES — the candidate has told you in advance how they want certain "
                + "recurring recruiter situations handled. For each entry below, SITUATION describes what the "
                + "recruiter is doing or asking (match it by meaning/intent, not literal wording — the actual "
                + "message will rarely use the same words), and GUIDANCE describes what the candidate wants "
                + "conveyed in that case. If the current message matches a SITUATION, base your reply on that "
                + "GUIDANCE's meaning, but phrase it naturally and freshly in your own words each time — do not "
                + "repeat the exact same sentence verbatim across different replies, so it doesn't read as a "
                + "canned, copy-pasted line:");
        for (LinkedinReplyRule rule : rules) {
            sb.append("\n- SITUATION: ").append(rule.getSituation())
              .append(" | GUIDANCE: ").append(rule.getGuidance());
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
