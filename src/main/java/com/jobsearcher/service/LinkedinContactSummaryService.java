package com.jobsearcher.service;

import com.jobsearcher.manager.LinkedinChatMessageManager;
import com.jobsearcher.manager.LinkedinManagedContactManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.LinkedinChatMessage;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Computes an editable gist of one managed LinkedIn contact's transcript on demand, for the "summarize"
 * widget on the Profile page's "Recent activity" pill. Structural twin of {@link FacebookPostSummaryService}:
 * same persisted-queue idiom keyed by the thread id ({@link RateLimiterService#enqueuePersisted}, dedup via
 * {@link RateLimiterService#isJobQueued}), same active-engine call, same in-memory last-error map — the
 * finished (or candidate-edited) result lands on {@link com.jobsearcher.model.LinkedinManagedContact#getSummaryText()}.
 */
@Service
public class LinkedinContactSummaryService {

    private static final Logger log = LoggerFactory.getLogger(LinkedinContactSummaryService.class);

    private static final String PROMPT = "Summarize the LinkedIn conversation below between a job candidate "
            + "(\"Me\") and a recruiter/contact (\"Recruiter\") in 2-4 short sentences, in the conversation's "
            + "own language. Focus on what the recruiter is offering/asking and where things currently stand. "
            + "Respond with plain text only, no headings, no markdown.";

    /** Per-request-type model override — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. Configured on {@code /llm-config}. */
    public static final String MODEL_OVERRIDE_KEY = "linkedin_contact_summary_model_override";

    private final LinkedinChatMessageManager chatMessageManager;
    private final LinkedinManagedContactManager managedContactManager;
    private final ModelOverrideManager modelOverrideManager;
    private final RateLimiterService rateLimiterService;

    /** Same tradeoff as {@link FacebookPostSummaryService#lastErrors}: in-memory only, lets the button show *why* a computation failed. */
    private final Map<String, String> lastErrors = new ConcurrentHashMap<>();

    public LinkedinContactSummaryService(LinkedinChatMessageManager chatMessageManager,
                                          LinkedinManagedContactManager managedContactManager,
                                          ModelOverrideManager modelOverrideManager,
                                          RateLimiterService rateLimiterService) {
        this.chatMessageManager = chatMessageManager;
        this.managedContactManager = managedContactManager;
        this.modelOverrideManager = modelOverrideManager;
        this.rateLimiterService = rateLimiterService;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.LINKEDIN_CONTACT_SUMMARY, this::runHandler);
    }

    public void enqueue(String threadId) {
        if (rateLimiterService.isQuotaExhausted()) {
            log.info("LinkedIn contact summarize enqueue skipped for threadId={}: quota exhausted", threadId);
            return;
        }
        if (rateLimiterService.isJobQueued(threadId, RateLimiterService.RequestType.LINKEDIN_CONTACT_SUMMARY)) return;
        lastErrors.remove(threadId);
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        Map<String, String> payload = new HashMap<>();
        payload.put("threadId", threadId);
        payload.put("source", "webapp:LinkedinContactSummaryService (\"Summarize\" widget on Recent-activity pill)");
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.LINKEDIN_CONTACT_SUMMARY, threadId, payload);
    }

    public boolean isQueued(String threadId) {
        return rateLimiterService.isJobQueued(threadId, RateLimiterService.RequestType.LINKEDIN_CONTACT_SUMMARY);
    }

    /** Thread ids with a summarize request currently queued/running — lets a page load restore a "waiting…" widget state without a per-row round-trip. */
    public Set<String> queuedThreadIds() {
        return rateLimiterService.queuedJobIds(RateLimiterService.RequestType.LINKEDIN_CONTACT_SUMMARY);
    }

    public String getLastError(String threadId) {
        return lastErrors.get(threadId);
    }

    /** Clears any queued request and the stored summary — the "Clear" action on the summary panel, so it can be regenerated from scratch. */
    public void clear(String threadId) {
        rateLimiterService.removeQueued(threadId);
        lastErrors.remove(threadId);
        managedContactManager.clearSummary(threadId);
    }

    private Map<String, Object> runHandler(Map<String, String> payload) throws Exception {
        String threadId = payload.get("threadId");
        try {
            computeAndSave(threadId, payload);
            lastErrors.remove(threadId);
            return Map.of("threadId", threadId);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String message = RateLimiterService.responseBodyOrMessage(cause);
            log.warn("LinkedIn contact summarize failed for threadId={}: {}", threadId, message);
            lastErrors.put(threadId, message);
            throw e;
        }
    }

    private void computeAndSave(String threadId, Map<String, String> payload) throws Exception {
        List<LinkedinChatMessage> history = chatMessageManager.findHistory(threadId);
        if (history.isEmpty()) {
            throw new IllegalStateException("No transcript to summarize yet");
        }

        // Provider+model override fixed into the payload at enqueue time (see MODEL_OVERRIDE_KEY);
        // falls back to the globally-active engine's own cascade if absent.
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        if (!engine.isConfigured()) {
            throw new IllegalStateException(engine.getProviderId() + " is not configured on /llm-config");
        }
        String model = payload.getOrDefault("llmModel", "");

        StringBuilder transcript = new StringBuilder();
        for (LinkedinChatMessage m : history) {
            String sender = "me".equals(m.getSender()) ? "Me" : "Recruiter";
            transcript.append(sender).append(": ").append(m.getText()).append("\n");
        }
        String fullPrompt = PROMPT + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\nCONVERSATION (oldest first):\n" + PromptSafety.wrapUntrusted(transcript.toString().trim());

        log.info("LinkedIn contact summarize: computing for threadId={} via {}", threadId, engine.getProviderId());
        LLMAbstractEngine.LlmAnswer answer = engine.submitFromWithModel(fullPrompt, model);

        managedContactManager.saveSummary(threadId, answer.text().trim());
    }
}
