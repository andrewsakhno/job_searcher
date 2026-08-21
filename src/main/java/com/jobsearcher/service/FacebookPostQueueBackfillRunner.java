package com.jobsearcher.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Catch-up sweep for FB posts that were never queued for summarize/relevance: posts scraped before
 * these features existed, and posts whose per-post {@code enqueueIfEligible} call at ingest time
 * (see {@code ExtensionApiController#ingestFacebookPosts}) was skipped because
 * {@link RateLimiterService#isQuotaExhausted()} was true at that moment and never retried. Unlike the
 * other {@code *BackfillRunner}s (one-time DB migrations), this is meant to run on every startup —
 * each call re-derives "still missing" from the DB ({@code FacebookPostManager#findIdsMissingSummary}/
 * {@code findIdsMissingRelevance}) and {@link FacebookPostSummaryService#enqueueIfEligible}/
 * {@link FacebookPostRelevanceService#enqueueIfEligible} dedup against the persisted queue, so it's a
 * no-op once nothing is left to catch up. Both {@code SUMMARIZE_FB_POST} and {@code RELEVANCE_FB_POST}
 * ride the same {@code RateLimiterService} lane ({@code queueLane}) as every other request type, so
 * queuing both here still serializes through the one shared queue — no separate lane is created.
 * Runs after {@link RateLimiterService#rehydrateOnStartup} (an {@code ApplicationReadyEvent} listener,
 * which itself runs after every {@code ApplicationRunner}) would otherwise race it; ordered last among
 * runners to be safe, since a rehydrated in-flight request already satisfies {@code isJobQueued} dedup
 * either way.
 */
@Component
@Order(Integer.MAX_VALUE)
public class FacebookPostQueueBackfillRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(FacebookPostQueueBackfillRunner.class);

    private final FacebookPostSummaryService summaryService;
    private final FacebookPostRelevanceService relevanceService;

    public FacebookPostQueueBackfillRunner(FacebookPostSummaryService summaryService,
                                            FacebookPostRelevanceService relevanceService) {
        this.summaryService = summaryService;
        this.relevanceService = relevanceService;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("FB post queue backfill: enqueuing every eligible post still missing a summary/relevance score.");
        summaryService.enqueueAllEligible();
        relevanceService.enqueueAllEligible();
    }
}
