package com.jobsearcher.service;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Live "LinkedIn agent" status for the {@code /profile} page's LinkedIn Agent tab — pushes each
 * stage of {@link LinkedinChatReplyService#runGenerate} (started/drafted/needs-input/sent/error) to
 * every open browser tab over Server-Sent Events, so the panel reflects what the extension is doing
 * without polling. No history here — {@link com.jobsearcher.model.LinkedinBotLog} (via {@code
 * GET /api/extension/linkedin-chat/bot-logs}) is the durable record; this is transient, in-memory,
 * fan-out only, and drops silently if nobody's listening.
 */
@Service
public class LinkedinAgentStatusService {

    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L);
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(e -> emitters.remove(emitter));
        return emitter;
    }

    /** {@code stage}: started|drafted|needs-input|sent|error. {@code detail} is a short human-readable line (reply/interpretation/error message). */
    public void publish(String stage, String threadId, String contactName, String detail) {
        Map<String, Object> event = new HashMap<>();
        event.put("stage", stage);
        event.put("threadId", threadId);
        event.put("contactName", contactName);
        event.put("detail", detail);
        event.put("at", Instant.now().toString());
        broadcast("agent-status", event);
    }

    /**
     * A thread's durable transcript changed outside of {@link #publish} — e.g. the extension's
     * fire-and-forget scrape POST to {@code ExtensionApiController#appendLinkedinChatHistory} landed new
     * rows without ever going through {@link LinkedinChatReplyService#runGenerate}. Distinct event name
     * from {@code agent-status} so the panel's "Idle/Drafting.../Sent" status text isn't clobbered by a
     * plain scrape — the frontend only uses this to re-pull the contact list/open chat.
     */
    public void publishHistoryUpdated(String threadId) {
        Map<String, Object> event = new HashMap<>();
        event.put("threadId", threadId);
        event.put("at", Instant.now().toString());
        broadcast("history-updated", event);
    }

    private void broadcast(String eventName, Map<String, Object> event) {
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name(eventName).data(event, MediaType.APPLICATION_JSON));
            } catch (IOException e) {
                emitters.remove(emitter);
            }
        }
    }
}
