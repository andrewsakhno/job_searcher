package com.jobsearcher.service;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Paces every external-LLM (MCP) action that drives LinkedIn pages through the candidate's browser
 * (job search / job details) so the account never looks like a bot. Chat tools are deliberately not
 * routed through here. Each action is one "click"; clicks are spaced {@code intervalSecs} apart, and
 * after every {@code clicksPerBatch} clicks a longer pause follows. The pause lengths cycle through
 * {@code batchPausesMinutes} (default "10,15": batch 1 -> 10 min, batch 2 -> 15 min, batch 3 -> 10 min, ...).
 * All three values live in {@code js_properties} and are re-read on every call, so a change saved in the
 * webapp applies immediately. Pacing state is in memory (a restart starts a fresh batch).
 */
@Service
public class LinkedinRateLimiter {

    public static final String CLICKS_PER_BATCH_KEY = "linkedin_rl_clicks_per_batch";
    public static final String INTERVAL_SECS_KEY = "linkedin_rl_click_interval_secs";
    public static final String BATCH_PAUSES_MINUTES_KEY = "linkedin_rl_batch_pauses_minutes";

    public static final long DEFAULT_CLICKS_PER_BATCH = 10;
    public static final long DEFAULT_INTERVAL_SECS = 60;
    public static final String DEFAULT_BATCH_PAUSES_MINUTES = "10,15";

    /** Waits up to this long are slept off inside the call; longer ones are rejected so an MCP client isn't blocked for minutes. */
    static final long MAX_BLOCKING_WAIT_MS = TimeUnit.SECONDS.toMillis(120);

    private final JsPropertyManager jsPropertyManager;

    private long nextAllowedAtMs = 0;
    private long clicksInBatch = 0;
    private long batchIndex = 0;

    public LinkedinRateLimiter(JsPropertyManager jsPropertyManager) {
        this.jsPropertyManager = jsPropertyManager;
    }

    /**
     * Reserves the next click slot and sleeps until it opens.
     *
     * @throws IllegalStateException if the slot opens later than {@link #MAX_BLOCKING_WAIT_MS} (nothing is reserved then)
     */
    public void acquire() throws InterruptedException {
        long waitMs = reserve();
        if (waitMs > 0) Thread.sleep(waitMs);
    }

    private synchronized long reserve() {
        long now = System.currentTimeMillis();
        long start = Math.max(now, nextAllowedAtMs);
        long waitMs = start - now;
        if (waitMs > MAX_BLOCKING_WAIT_MS) {
            throw new IllegalStateException("LinkedIn rate limit: next click allowed in " + TimeUnit.MILLISECONDS.toSeconds(waitMs)
                    + "s (batch pause). Retry later.");
        }
        long perBatch = longProperty(CLICKS_PER_BATCH_KEY, DEFAULT_CLICKS_PER_BATCH);
        clicksInBatch++;
        if (clicksInBatch >= perBatch) {
            List<Long> pauses = pausesMinutes();
            long pauseMinutes = pauses.get((int) (batchIndex % pauses.size()));
            nextAllowedAtMs = start + TimeUnit.MINUTES.toMillis(pauseMinutes);
            clicksInBatch = 0;
            batchIndex++;
        } else {
            nextAllowedAtMs = start + TimeUnit.SECONDS.toMillis(longProperty(INTERVAL_SECS_KEY, DEFAULT_INTERVAL_SECS));
        }
        return waitMs;
    }

    /** Parsed {@link #BATCH_PAUSES_MINUTES_KEY}; falls back to the default list when unset or unparseable. */
    List<Long> pausesMinutes() {
        String raw = jsPropertyManager.findById(BATCH_PAUSES_MINUTES_KEY).map(JsProperty::getValue).orElse(DEFAULT_BATCH_PAUSES_MINUTES);
        List<Long> parsed = parsePauses(raw);
        return parsed.isEmpty() ? parsePauses(DEFAULT_BATCH_PAUSES_MINUTES) : parsed;
    }

    public static List<Long> parsePauses(String raw) {
        List<Long> out = new ArrayList<>();
        for (String part : (raw == null ? "" : raw).split(",")) {
            try {
                long v = Long.parseLong(part.trim());
                if (v > 0) out.add(v);
            } catch (NumberFormatException ignored) {
                // skip malformed entries
            }
        }
        return out;
    }

    public long getClicksPerBatch() {
        return longProperty(CLICKS_PER_BATCH_KEY, DEFAULT_CLICKS_PER_BATCH);
    }

    public long getIntervalSecs() {
        return longProperty(INTERVAL_SECS_KEY, DEFAULT_INTERVAL_SECS);
    }

    public String getBatchPausesMinutes() {
        return pausesMinutes().stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse(DEFAULT_BATCH_PAUSES_MINUTES);
    }

    /** Persists new settings; callers validate beforehand. */
    public void save(long clicksPerBatch, long intervalSecs, String batchPausesMinutes) {
        jsPropertyManager.save(new JsProperty(CLICKS_PER_BATCH_KEY, String.valueOf(clicksPerBatch)));
        jsPropertyManager.save(new JsProperty(INTERVAL_SECS_KEY, String.valueOf(intervalSecs)));
        jsPropertyManager.save(new JsProperty(BATCH_PAUSES_MINUTES_KEY, batchPausesMinutes));
    }

    private long longProperty(String key, long fallback) {
        return jsPropertyManager.findById(key)
                .map(JsProperty::getValue)
                .map(v -> {
                    try {
                        long parsed = Long.parseLong(v.trim());
                        return parsed > 0 ? parsed : fallback;
                    } catch (NumberFormatException e) {
                        return fallback;
                    }
                })
                .orElse(fallback);
    }
}
