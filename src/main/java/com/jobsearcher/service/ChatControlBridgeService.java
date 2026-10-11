package com.jobsearcher.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.model.ChatControlCommand;
import com.jobsearcher.model.ChatControlCommandStatus;
import com.jobsearcher.repository.ChatControlCommandRepository;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Durable bridge from an external MCP client's {@code chat_send_message} tool call (see {@code
 * com.jobsearcher.mcp.ExtensionMcpConfig}) to whichever LinkedIn messaging tab the candidate's Chrome
 * extension side panel currently has open — the send-specific counterpart to {@link
 * ExtensionDebugCommandService}'s in-memory-only debug queue. Every command is persisted ({@link
 * ChatControlCommand}) before it's broadcast, so a server restart or a side panel that was briefly
 * closed doesn't silently lose it: {@link #pendingCatchup} lets a (re)connecting panel pick up anything
 * still {@code PENDING}. Delivery is push (Server-Sent Events, same fan-out shape as {@link
 * LinkedinAgentStatusService}) rather than the debug bridge's 2-second poll, so a command lands as soon
 * as a panel is listening instead of averaging a second of poll lag on top of its own execution time.
 */
@Service
public class ChatControlBridgeService {

    private final ChatControlCommandRepository repository;
    private final ObjectMapper objectMapper;
    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    /** Fast-path completion signal for whichever request thread is blocked in {@link #dispatchAndWait} — a best-effort optimization on top of the durable row; a future missing here (e.g. this JVM restarted mid-wait) just means that one caller's HTTP request times out, the row itself is still there for the next attempt. */
    private final Map<Long, CompletableFuture<Map<String, Object>>> waiting = new ConcurrentHashMap<>();

    /** The extension's service worker polls {@link #pendingCatchup} on a 30s alarm; a poll newer than this means a live extension is on the other end (replaces the old "an SSE panel is connected" liveness gate). */
    private static final Duration EXTENSION_ALIVE_WINDOW = Duration.ofSeconds(90);
    private volatile Instant lastPollAt = Instant.EPOCH;

    public ChatControlBridgeService(ChatControlCommandRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L);
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(e -> emitters.remove(emitter));
        return emitter;
    }

    /**
     * Persists a new command, broadcasts it to every connected side panel, and returns a future that
     * completes once {@link #complete} is called for it (by whichever panel actually claims and
     * executes it) or times out after {@code timeoutSeconds} — mirrors {@code
     * ExtensionDebugCommandService#enqueueAndWait}'s shape so the MCP tool handler blocks on it the
     * same way the existing debug tools do.
     *
     * <p>Requires at least one side panel connected right now ({@link #emitters} non-empty) — an
     * external MCP client must never be able to reach the candidate's LinkedIn account while they don't
     * have the extension's side panel open to see it happening. Rejects immediately, without persisting
     * a row, when nothing is connected, rather than queuing the command for {@link #pendingCatchup} to
     * hand to whatever panel happens to open next (possibly minutes or hours later, with no one watching
     * at dispatch time).
     */
    @Transactional
    public CompletableFuture<Map<String, Object>> dispatchAndWait(String type, String threadId, Map<String, Object> payload, long timeoutSeconds) {
        if (Duration.between(lastPollAt, Instant.now()).compareTo(EXTENSION_ALIVE_WINDOW) > 0) {
            CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
            future.complete(Map.of("sent", false, "error", "the Chrome extension has not polled the backend recently (is Chrome running with the extension enabled?)"));
            return future;
        }
        ChatControlCommand command = repository.save(new ChatControlCommand(type, threadId, toJson(payload)));
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        waiting.put(command.getId(), future);
        broadcastCommand(command, payload);
        return future.orTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .whenComplete((r, e) -> {
                    waiting.remove(command.getId());
                    if (e != null) markTimedOutIfStillPending(command.getId());
                });
    }

    /**
     * Called once the MCP caller's own wait gives up on a command no side panel ever claimed — without
     * this, the row stays {@code PENDING} forever and {@link #pendingCatchup} keeps handing it to the
     * next side panel that connects, so a message the caller already treated as failed could still get
     * typed and sent minutes or hours later with no MCP client watching. Guarded on still-{@code PENDING}
     * so it never clobbers a claim that was racing the timeout.
     */
    @Transactional
    public void markTimedOutIfStillPending(Long id) {
        ChatControlCommand command = repository.findById(id).orElse(null);
        if (command != null && command.getStatus() == ChatControlCommandStatus.PENDING) {
            command.complete(ChatControlCommandStatus.ERROR, toJson(Map.of("error", "timed out waiting for the side panel to claim this command")));
        }
    }

    /** Every command a (re)connecting side panel should treat as if it had just been pushed — see the class javadoc. */
    @Transactional(readOnly = true)
    public List<ChatControlCommand> pendingCatchup() {
        lastPollAt = Instant.now();
        return repository.findByStatusOrderByCreatedAtAsc(ChatControlCommandStatus.PENDING);
    }

    /** See {@link ChatControlCommandRepository#claim} — only one side panel window ever wins this for a given command. */
    @Transactional
    public boolean claim(Long id) {
        return repository.claim(id) > 0;
    }

    /** Called once the claiming side panel has actually executed the command against the page. */
    @Transactional
    public boolean complete(Long id, Map<String, Object> result, boolean error) {
        ChatControlCommand command = repository.findById(id).orElse(null);
        if (command == null) return false;
        command.complete(error ? ChatControlCommandStatus.ERROR : ChatControlCommandStatus.DONE, toJson(result));
        CompletableFuture<Map<String, Object>> future = waiting.get(id);
        if (future != null) future.complete(result);
        return true;
    }

    private void broadcastCommand(ChatControlCommand command, Map<String, Object> payload) {
        Map<String, Object> event = new HashMap<>();
        event.put("id", command.getId());
        event.put("type", command.getType());
        event.put("threadId", command.getThreadId());
        event.put("payload", payload);
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name("command").data(event, MediaType.APPLICATION_JSON));
            } catch (IOException e) {
                emitters.remove(emitter);
            }
        }
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            return "{}";
        }
    }
}
