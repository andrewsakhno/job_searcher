package com.jobsearcher.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.LinkedinChatMessageManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.service.llm.LLMAbstractEngine;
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
 * POC: tags one newly-scraped LinkedIn chat message from a contact with whether they appear to be
 * asking the candidate for a CV, plus (if so) the job description text located anywhere in the
 * transcript up to and including that message — a JD and the CV request can land in different
 * messages, so the model needs the whole transcript-so-far to correlate them rather than Java code
 * walking the message list. Written directly onto that {@link com.jobsearcher.model.LinkedinChatMessage}
 * row (see {@link LinkedinChatMessageManager#updateCvIntentClassification}) — there is no push/poll
 * signal to the extension yet; the classified history itself is the artifact this POC is validating
 * before any consuming flow gets built on top of it.
 *
 * <p>Enqueued fire-and-forget by {@code ExtensionApiController#appendLinkedinChatHistory} for every
 * new "them" row on every scrape of a managed thread — independent of whether a reply draft is being
 * generated at that moment ({@link LinkedinChatReplyService}), unlike this POC's first iteration which
 * ran classification inline with drafting and reclassified the whole transcript on every draft.
 */
@Service
public class LinkedinCvIntentClassifierService {

    private static final Logger log = LoggerFactory.getLogger(LinkedinCvIntentClassifierService.class);

    /**
     * Model override for this classification pass — same {@code "PROVIDER|MODEL"} composite /
     * {@code /api/llm-config/model-override/{type}} mechanism as every other request type. Blank falls
     * back to the app's active engine/cascade. Cheap, single-purpose classification — the whole point of
     * a dedicated request type is to be able to point this at a local Ollama model independent of
     * whatever model drafts the actual reply.
     */
    public static final String MODEL_OVERRIDE_KEY = "linkedin_cv_intent_model_override";

    /**
     * Disabled for now: feeding the whole transcript to a per-message classifier turned out to be the
     * wrong shape (this idea is still being reworked towards per-message-only classification, with a
     * manually curated key:value RAG store as the intended replacement — see the classifications
     * feature on {@code LinkedinContactClassification}). Left wired end-to-end (request type, model
     * override, DB columns, this service) rather than ripped out, since the automatic path will likely
     * come back once that design settles. Flip to {@code true} to resume enqueueing.
     */
    public static final boolean ENABLED = false;

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final RateLimiterService rateLimiterService;
    private final ModelOverrideManager modelOverrideManager;
    private final LinkedinChatMessageManager chatMessageManager;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public LinkedinCvIntentClassifierService(RateLimiterService rateLimiterService,
                                              ModelOverrideManager modelOverrideManager,
                                              LinkedinChatMessageManager chatMessageManager) {
        this.rateLimiterService = rateLimiterService;
        this.modelOverrideManager = modelOverrideManager;
        this.chatMessageManager = chatMessageManager;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.LINKEDIN_CV_INTENT_CLASSIFY, this::runClassify);
    }

    /**
     * {@code messagesSoFar} is the full transcript up to and including the message at {@code position}
     * (oldest first, {@code {sender, text}} per entry — same shape {@code content.js#scrapeLinkedInChat}
     * already returns). Fire-and-forget: the caller doesn't wait on or poll this, the result lands on
     * the {@code linkedin_chat_messages} row directly once the queue gets to it.
     */
    public void enqueue(String threadId, int position, List<Map<String, String>> messagesSoFar) {
        if (!ENABLED) {
            return;
        }
        Map<String, String> payload = new HashMap<>();
        payload.put("threadId", threadId);
        payload.put("position", String.valueOf(position));
        payload.put("source", "chrome-extension:LinkedinCvIntentClassifierService (fired on every new message appended to the durable LinkedIn chat transcript, regardless of which watch scraped it)");
        try {
            payload.put("messages", objectMapper.writeValueAsString(messagesSoFar));
        } catch (Exception e) {
            log.warn("LinkedIn CV intent classify: could not serialize transcript for {}#{}, skipping", threadId, position);
            return;
        }
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.LINKEDIN_CV_INTENT_CLASSIFY, payload);
    }

    private Map<String, Object> runClassify(Map<String, String> payload) throws Exception {
        String threadId = payload.get("threadId");
        int position = Integer.parseInt(payload.get("position"));
        List<Map<String, String>> messages = objectMapper.readValue(payload.getOrDefault("messages", "[]"),
                new TypeReference<List<Map<String, String>>>() {});

        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String model = payload.getOrDefault("llmModel", "");
        if (!engine.isConfigured()) {
            log.warn("LinkedIn CV intent classify: {} is not configured, skipping {}#{}", engine.getProviderId(), threadId, position);
            return Map.of();
        }

        StringBuilder transcript = new StringBuilder();
        for (Map<String, String> m : messages) {
            String sender = "me".equals(m.get("sender")) ? "Me" : "Recruiter";
            transcript.append(sender).append(": ").append(m.getOrDefault("text", "")).append("\n");
        }
        String prompt = "Review the ENTIRE conversation below between a job candidate (\"Me\") and a "
                + "recruiter/contact (\"Recruiter\"). Two things can appear in different messages, the same "
                + "message, or not at all:\n"
                + "1. Whether the Recruiter has asked the candidate to send/share their CV or resume, at any "
                + "point in the conversation.\n"
                + "2. The job description text, if the Recruiter has posted one anywhere in the conversation "
                + "(may be a separate message from the CV request, may be absent entirely).\n\n"
                + "Respond ONLY with valid JSON (no code fences, no commentary) matching exactly this schema: "
                + "{\"cvRequested\": true|false, \"jobDescription\": \"the extracted job description text if "
                + "found anywhere above, else an empty string\"}\n\n"
                + PromptSafety.INJECTION_GUARD
                + "\n\nCONVERSATION (oldest first):\n" + PromptSafety.wrapUntrusted(transcript.toString().trim());

        String response = engine.submitFrom(prompt, model);
        boolean cvRequested = false;
        String jobDescription = "";
        try {
            JsonNode root = objectMapper.readTree(stripCodeFence(response));
            cvRequested = root.path("cvRequested").asBoolean(false);
            jobDescription = root.path("jobDescription").asText("").trim();
        } catch (Exception e) {
            log.warn("LinkedIn CV intent classify: response for {}#{} was not valid JSON, treating as not requested", threadId, position);
        }
        log.info("LinkedIn CV intent classify: {}#{} cvRequested={}, jobDescription {} chars", threadId, position, cvRequested, jobDescription.length());
        chatMessageManager.updateCvIntentClassification(threadId, position, cvRequested, jobDescription.isBlank() ? null : jobDescription);

        Map<String, Object> result = new HashMap<>();
        result.put("cvRequested", cvRequested);
        return result;
    }

    private String stripCodeFence(String text) {
        Matcher m = CODE_FENCE.matcher(text);
        return m.find() ? m.group(1) : text.trim();
    }
}
