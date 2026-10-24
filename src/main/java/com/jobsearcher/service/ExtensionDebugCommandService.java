package com.jobsearcher.service;

import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * In-memory command queue bridging the MCP server ({@link com.jobsearcher.mcp.ExtensionMcpConfig}) to
 * the Chrome extension's side panel: a tool call {@link #enqueueAndWait} drops a command on the queue
 * and blocks on its future, the side panel polls {@code GET /api/extension/debug/next-command} (only
 * while it's actually open — see {@code sidepanel.js}) and forwards it to {@code content.js} against
 * the active tab, then reports the result back via {@code POST /api/extension/debug/result/{id}} which
 * completes the future. Deliberately not persisted — this is a live debugging channel for whatever tab
 * the candidate currently has open, not a durable job queue like every other enqueue/poll flow in this
 * app (e.g. {@link RateLimiterService}).
 */
@Service
public class ExtensionDebugCommandService {

    /** {@code payload} is merged as-is into the {@code content.js} message the side panel relays this command to (e.g. {@code {text: "..."}} for an insert/send command) — empty for a payload-less command like the scrape diagnostic. */
    public record PendingCommand(String id, String type, Map<String, Object> payload) {}

    /** A side panel polls every second; no poll for this long means it's closed or its window is throttled/asleep. */
    private static final long CONNECTED_POLL_WINDOW_MILLIS = 5_000;

    private final Queue<PendingCommand> queue = new ConcurrentLinkedQueue<>();
    private volatile long lastPollTimestamp;
    private final Map<String, CompletableFuture<Map<String, Object>>> pending = new ConcurrentHashMap<>();

    /** Queues one payload-less command of {@code type} — see {@link #enqueueAndWait(String, Map, long)}. */
    public CompletableFuture<Map<String, Object>> enqueueAndWait(String type, long timeoutSeconds) {
        return enqueueAndWait(type, Map.of(), timeoutSeconds);
    }

    /** Queues one command of {@code type} (+ optional {@code payload}) and returns a future that completes once the extension reports back, or times out after {@code timeoutSeconds} if no side panel ever picks it up. */
    public CompletableFuture<Map<String, Object>> enqueueAndWait(String type, Map<String, Object> payload, long timeoutSeconds) {
        String id = UUID.randomUUID().toString();
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        pending.put(id, future);
        queue.add(new PendingCommand(id, type, payload == null ? Map.of() : payload));
        return future.orTimeout(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete((r, e) -> pending.remove(id));
    }

    /** Called by the side panel's poll loop; each command is handed to exactly one poller. */
    public Optional<PendingCommand> pollNext() {
        lastPollTimestamp = System.currentTimeMillis();
        return Optional.ofNullable(queue.poll());
    }

    /** True when some side panel polled within {@link #CONNECTED_POLL_WINDOW_MILLIS} — lets callers fail fast instead of waiting out a full command timeout. */
    public boolean isExtensionConnected() {
        return System.currentTimeMillis() - lastPollTimestamp < CONNECTED_POLL_WINDOW_MILLIS;
    }

    /** Called by the side panel once it has executed a command against the active tab's content script. */
    public boolean complete(String id, Map<String, Object> result) {
        CompletableFuture<Map<String, Object>> future = pending.get(id);
        if (future == null) {
            return false;
        }
        future.complete(result);
        return true;
    }
}
