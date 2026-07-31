package com.jobsearcher.service;

import com.jobsearcher.manager.GmailInboxMessageManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.GmailInboxMessage;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.mail.AbstractMailFetcher;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Fetches "Вся почта" message bodies on demand — the lazy half of {@link GmailInboxSyncService}'s split:
 * that class only lists ids + fetches lightweight metadata up front, leaving every stub row's {@code
 * bodyText} {@code null}/{@code PENDING}; this class fills it in when a row is actually clicked, via
 * {@link AbstractMailFetcher#fetch} (the same {@code format=full} call {@code ApplicationEmailMatchService}
 * uses).
 *
 * <p>A pool of {@code N} daemon worker threads all drain the same FIFO {@link BlockingQueue} — the standard
 * multi-consumer pattern ({@link BlockingQueue#take()} is thread-safe, so the consume side needs no extra
 * synchronization). The pool size is persisted under the {@link #THREAD_COUNT_KEY} {@code js_properties} key
 * and is runtime-resizable via {@link #setPoolSize(int)} (both startup and the live config endpoint share
 * that one code path); it never drops below 1, so the queue always keeps draining. A {@code
 * ConcurrentHashMap}-backed in-flight set makes {@link #enqueue} idempotent — clicking the same still-queued
 * row twice (e.g. a slow poll re-triggering) doesn't double-enqueue it.
 *
 * <p>Each row's {@code contentStatus} walks {@code PENDING → QUEUED} (on enqueue) {@code → REQUESTED} (right
 * before the outbound Gmail call) {@code → FETCHED}/{@code FAILED} (on completion), so the frontend poll can
 * distinguish "waiting in queue" from "network call in flight".
 */
@Service
public class GmailContentFetchQueue {

    private static final Logger log = LoggerFactory.getLogger(GmailContentFetchQueue.class);

    /** {@code js_properties} key holding the persisted worker-pool size (see {@link #setPoolSize}). */
    public static final String THREAD_COUNT_KEY = "mail_fetch_thread_count";
    public static final int DEFAULT_THREAD_COUNT = 1;

    private final AbstractMailFetcher mailFetcher;
    private final GmailOAuthService oauthService;
    private final GmailInboxMessageManager gmailInboxMessageManager;
    private final JsPropertyManager jsPropertyManager;

    private final BlockingQueue<Job> queue = new LinkedBlockingQueue<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    /** Live worker threads, guarded by {@code this} — mutated only through {@link #setPoolSize}/{@link #shutdown}. */
    private final List<Thread> workers = new ArrayList<>();
    /** Monotonic counter for unique worker thread names (never reused, even across shrink/grow). */
    private int threadSeq = 0;

    private record Job(Long userId, String gmailMessageId) {}

    public GmailContentFetchQueue(AbstractMailFetcher mailFetcher,
                                  GmailOAuthService oauthService,
                                  GmailInboxMessageManager gmailInboxMessageManager,
                                  JsPropertyManager jsPropertyManager) {
        this.mailFetcher = mailFetcher;
        this.oauthService = oauthService;
        this.gmailInboxMessageManager = gmailInboxMessageManager;
        this.jsPropertyManager = jsPropertyManager;
        setPoolSize(readPersistedThreadCount());
    }

    /** Reads the persisted worker count from {@code js_properties}, defaulting to {@link #DEFAULT_THREAD_COUNT} if absent/unparseable. */
    private int readPersistedThreadCount() {
        return jsPropertyManager.findById(THREAD_COUNT_KEY)
                .map(JsProperty::getValue)
                .map(value -> {
                    try {
                        return Integer.parseInt(value.trim());
                    } catch (NumberFormatException e) {
                        return DEFAULT_THREAD_COUNT;
                    }
                })
                .orElse(DEFAULT_THREAD_COUNT);
    }

    /**
     * Adjusts the live worker count up or down, clamped to a minimum of 1 (the queue must always keep
     * draining). Growing starts {@code n - current} new daemon threads on {@link #processLoop}; shrinking
     * interrupts {@code current - n} of them — an interrupt unblocks a worker parked in {@link
     * BlockingQueue#take()} and {@link #processLoop} returns, or, if the worker is mid-{@link #runJob}, it
     * finishes that job before noticing the flag on its next loop turn. Same code path used at construction
     * and by the live config endpoint. Safe to call before any workers exist.
     */
    public synchronized void setPoolSize(int n) {
        int target = Math.max(1, n);
        int current = workers.size();
        if (target > current) {
            for (int i = current; i < target; i++) {
                Thread t = new Thread(this::processLoop, "gmail-content-fetch-" + (threadSeq++));
                t.setDaemon(true);
                workers.add(t);
                t.start();
            }
        } else if (target < current) {
            for (int i = current - 1; i >= target; i--) {
                Thread t = workers.remove(i);
                t.interrupt();
            }
        }
    }

    /** Current live worker-pool size — read back by the config endpoint. */
    public synchronized int getPoolSize() {
        return workers.size();
    }

    /** Key used for the in-flight de-dup set — scoped per user, same message id can't collide across users. */
    private static String key(Long userId, String gmailMessageId) {
        return userId + ":" + gmailMessageId;
    }

    /**
     * Queues a body fetch for this row if it isn't already in-flight. Safe to call repeatedly (e.g. from a
     * poll loop) — a no-op once the job is queued or already running. On a genuinely new enqueue, stamps the
     * row {@code QUEUED} so the frontend can show it's waiting.
     */
    public void enqueue(Long userId, String gmailMessageId) {
        if (!inFlight.add(key(userId, gmailMessageId))) return;
        gmailInboxMessageManager.updateStatus(userId, gmailMessageId, GmailInboxMessage.QUEUED);
        queue.add(new Job(userId, gmailMessageId));
    }

    private void processLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Job job = queue.take();
                try {
                    runJob(job);
                } finally {
                    inFlight.remove(key(job.userId(), job.gmailMessageId()));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("Gmail content fetch: unexpected error draining queue", e);
            }
        }
    }

    private void runJob(Job job) {
        try {
            String accessToken = oauthService.getAccessToken(job.userId());
            gmailInboxMessageManager.updateStatus(job.userId(), job.gmailMessageId(), GmailInboxMessage.REQUESTED);
            AbstractMailFetcher.MailMessage msg = mailFetcher.fetch(accessToken, job.gmailMessageId());
            if (msg == null) {
                gmailInboxMessageManager.updateBody(job.userId(), job.gmailMessageId(), null, GmailInboxMessage.FAILED);
                return;
            }
            gmailInboxMessageManager.updateBody(job.userId(), job.gmailMessageId(), msg.bodyText(), GmailInboxMessage.FETCHED);
        } catch (Exception e) {
            log.warn("Gmail content fetch: failed for message {}: {}", job.gmailMessageId(), e.getMessage());
            gmailInboxMessageManager.updateBody(job.userId(), job.gmailMessageId(), null, GmailInboxMessage.FAILED);
        }
    }

    @PreDestroy
    public synchronized void shutdown() {
        for (Thread t : workers) {
            t.interrupt();
        }
        workers.clear();
    }
}
