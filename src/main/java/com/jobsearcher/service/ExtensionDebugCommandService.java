package com.jobsearcher.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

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
    /** Polls arrive every second, so steady-state heartbeats are sampled rather than logged one per poll. */
    private static final long HEARTBEAT_LOG_INTERVAL_MILLIS = 5 * 60_000;

    private static final Logger log = LoggerFactory.getLogger(ExtensionDebugCommandService.class);

    private final Queue<PendingCommand> queue = new ConcurrentLinkedQueue<>();
    private final AtomicLong lastPollTimestamp = new AtomicLong();
    private volatile long lastHeartbeatLogTimestamp;
    /** Logs a disconnect once per silent gap, not on every MCP call made during it. */
    private volatile boolean disconnectLogged;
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

    /**
     * Called by the extension's poll loop; each command is handed to exactly one poller. {@code activeTabs}
     * (null from an older extension build) only feeds the heartbeat log: a poll after a silent gap logs the
     * reconnect, otherwise one heartbeat line per {@link #HEARTBEAT_LOG_INTERVAL_MILLIS}.
     */
    public Optional<PendingCommand> pollNext(Integer activeTabs) {
        long now = System.currentTimeMillis();
        long previous = lastPollTimestamp.getAndSet(now);
        if (now - previous >= CONNECTED_POLL_WINDOW_MILLIS) {
            disconnectLogged = false;
            lastHeartbeatLogTimestamp = now;
            if (previous == 0) {
                log.info("Extension ping received (active tabs: {}) — first poll since backend start", activeTabs);
            } else {
                log.info("Extension ping received (active tabs: {}) — reconnected after {} ms of silence (worker was asleep/disconnected)",
                        activeTabs, now - previous);
            }
        } else if (now - lastHeartbeatLogTimestamp >= HEARTBEAT_LOG_INTERVAL_MILLIS) {
            lastHeartbeatLogTimestamp = now;
            log.info("Extension ping received (active tabs: {})", activeTabs);
        }
        return Optional.ofNullable(queue.poll());
    }

    /** True when some side panel polled within {@link #CONNECTED_POLL_WINDOW_MILLIS} — lets callers fail fast instead of waiting out a full command timeout. */
    public boolean isExtensionConnected() {
        long silenceMillis = System.currentTimeMillis() - lastPollTimestamp.get();
        boolean connected = silenceMillis < CONNECTED_POLL_WINDOW_MILLIS;
        if (!connected && !disconnectLogged) {
            disconnectLogged = true;
            if (lastPollTimestamp.get() == 0) {
                log.warn("Extension disconnected: no poll received since backend start");
            } else {
                log.warn("Extension disconnected/sleeping: last poll {} ms ago", silenceMillis);
            }
        }
        return connected;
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
