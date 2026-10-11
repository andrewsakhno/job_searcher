package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Keeps LinkedIn job-search work and LinkedIn messaging work from running at the same time: both
 * drive the candidate's same logged-in browser, so interleaving them would navigate a tab out from
 * under the other. A call of one {@link Kind} runs immediately when the other kind is neither active
 * nor waiting; otherwise it is queued and the caller gets an immediate "queued, system is busy with ..."
 * answer naming the actions in the way. Queued calls run automatically, in order, once the other kind
 * has drained; their outcome is kept for {@link #lookup} (tool {@code linkedin_queued_result}).
 * Same-kind calls never block each other here (the extension and the rate limiter already serialize them),
 * except that they queue behind a waiting other-kind batch so neither side can starve.
 */
@Component
public class LinkedinActivityCoordinator {

    public enum Kind {
        JOBS("LinkedIn job search/reading"),
        MESSAGING("LinkedIn messaging");

        final String description;

        Kind(String description) {
            this.description = description;
        }
    }

    private enum Status { QUEUED, RUNNING, DONE, ERROR }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long RESULT_TTL_MS = 30 * 60 * 1000L;

    private static final class Pending {
        final String id;
        final String label;
        final long enqueuedAt = System.currentTimeMillis();
        final Supplier<McpSchema.CallToolResult> task;

        Pending(String id, String label, Supplier<McpSchema.CallToolResult> task) {
            this.id = id;
            this.label = label;
            this.task = task;
        }
    }

    private static final class Outcome {
        volatile Status status = Status.QUEUED;
        volatile String text;
        final String label;
        final long createdAt = System.currentTimeMillis();

        Outcome(String label) {
            this.label = label;
        }
    }

    private final Map<Kind, List<String>> active = new EnumMap<>(Kind.class);
    private final Map<Kind, Deque<Pending>> pending = new EnumMap<>(Kind.class);
    private final Map<String, Outcome> outcomes = new ConcurrentHashMap<>();
    private final ExecutorService drainer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "linkedin-activity-drainer");
        t.setDaemon(true);
        return t;
    });

    public LinkedinActivityCoordinator() {
        for (Kind k : Kind.values()) {
            active.put(k, new ArrayList<>());
            pending.put(k, new ArrayDeque<>());
        }
    }

    /** Runs {@code task} now, or queues it and returns a "queued" answer when the other kind is in the way. */
    public McpSchema.CallToolResult run(Kind kind, String label, Supplier<McpSchema.CallToolResult> task) {
        Kind other = other(kind);
        String queuedAnswer = null;
        synchronized (this) {
            if (active.get(other).isEmpty() && pending.get(other).isEmpty()) {
                active.get(kind).add(label);
            } else {
                String id = UUID.randomUUID().toString();
                pending.get(kind).add(new Pending(id, label, task));
                outcomes.put(id, new Outcome(label));
                queuedAnswer = queuedAnswer(kind, other, id);
            }
        }
        if (queuedAnswer != null) {
            return McpSchema.CallToolResult.builder().addTextContent(queuedAnswer).build();
        }
        try {
            return task.get();
        } finally {
            release(kind, label);
        }
    }

    /** Status/outcome of a queued call, for {@code linkedin_queued_result}; null when the id is unknown or expired. */
    public Map<String, Object> lookup(String queueId) {
        evictStale();
        Outcome o = outcomes.get(queueId);
        if (o == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("queueId", queueId);
        out.put("command", o.label);
        out.put("status", o.status.name());
        if (o.text != null) out.put("result", o.text);
        return out;
    }

    private String queuedAnswer(Kind kind, Kind other, String id) {
        List<String> running = new ArrayList<>(active.get(other));
        List<String> waiting = pending.get(other).stream().map(p -> p.label).toList();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("queued", true);
        answer.put("queueId", id);
        answer.put("positionInQueue", pending.get(kind).size());
        answer.put("reason", "The browser is busy with " + other.description + " actions, which cannot run alongside "
                + kind.description + ". Your command was queued and will run automatically once they finish.");
        answer.put("busyWithRunning", running);
        answer.put("busyWithWaiting", waiting);
        answer.put("howToGetResult", "Call linkedin_queued_result with this queueId later (results are kept 30 minutes).");
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(answer);
        } catch (Exception e) {
            return answer.toString();
        }
    }

    private void release(Kind kind, String label) {
        synchronized (this) {
            active.get(kind).remove(label);
            if (active.get(kind).isEmpty()) startNextBatch();
        }
    }

    /** Called with the lock held after a kind went idle: starts the oldest waiting batch if the other kind is idle too. */
    private void startNextBatch() {
        if (!active.get(Kind.JOBS).isEmpty() || !active.get(Kind.MESSAGING).isEmpty()) return;
        Kind next = null;
        long oldest = Long.MAX_VALUE;
        for (Kind k : Kind.values()) {
            Pending head = pending.get(k).peek();
            if (head != null && head.enqueuedAt < oldest) {
                oldest = head.enqueuedAt;
                next = k;
            }
        }
        if (next == null) return;
        final Kind kind = next;
        List<Pending> batch = new ArrayList<>(pending.get(kind));
        pending.get(kind).clear();
        batch.forEach(p -> active.get(kind).add(p.label));
        drainer.submit(() -> {
            for (Pending p : batch) {
                Outcome o = outcomes.get(p.id);
                if (o != null) o.status = Status.RUNNING;
                try {
                    McpSchema.CallToolResult r = p.task.get();
                    if (o != null) {
                        StringBuilder text = new StringBuilder();
                        if (r.content() != null) {
                            for (McpSchema.Content c : r.content()) {
                                if (c instanceof McpSchema.TextContent tc) text.append(tc.text());
                            }
                        }
                        o.text = text.toString();
                        o.status = Boolean.TRUE.equals(r.isError()) ? Status.ERROR : Status.DONE;
                    }
                } catch (RuntimeException e) {
                    if (o != null) {
                        o.text = String.valueOf(e.getMessage());
                        o.status = Status.ERROR;
                    }
                } finally {
                    release(kind, p.label);
                }
            }
        });
    }

    private void evictStale() {
        long now = System.currentTimeMillis();
        outcomes.entrySet().removeIf(e -> e.getValue().status != Status.QUEUED && e.getValue().status != Status.RUNNING
                && now - e.getValue().createdAt > RESULT_TTL_MS);
    }

    private static Kind other(Kind kind) {
        return kind == Kind.JOBS ? Kind.MESSAGING : Kind.JOBS;
    }
}
