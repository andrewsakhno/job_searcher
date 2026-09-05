package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.repository.JobPostingRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Idle-priority trickle that scores every vacancy {@link VectorMatchService} has never vector-matched
 * yet ({@code cv_match_vector_score} still {@code null}) — the free, LLM-generation-free "% match"
 * signal ({@code /vacancies}' "V" pill). {@code JobApiController#autoEnqueueMatchingScore} already
 * scores newly discovered vacancies (matching a preferred filter) synchronously as part of each search
 * run; this scheduler is the catch-up sweep for everything else already sitting in the DB (older rows,
 * non-preferred-matching rows, or ones that failed on an earlier attempt).
 *
 * <p>Deliberately one job per tick, not a batch like {@link VectorMatchRescoreScheduler}: {@link
 * VectorMatchService#scoreJob} can still fall back to a live network fetch of the posting page (via
 * {@link VacancyDescriptionRefresher}) for a job with no skill tags yet, and firing several of those at
 * once risks tripping a source site's rate limiting. Runs on its own {@link Thread#MIN_PRIORITY} thread
 * so this background catch-up never contends with request-handling or other LLM/embed traffic — see
 * {@code job-searcher.vector-match-backfill.*} ({@link JobSearcherProperties.VectorMatchBackfill}).
 */
@Service
public class VectorMatchBackfillScheduler {

    private static final Logger log = LoggerFactory.getLogger(VectorMatchBackfillScheduler.class);
    private static final String PARSE_SCORE_KEY = "parse_score_enabled";

    private final JobPostingRepository repository;
    private final JobSearcherProperties properties;
    private final VectorMatchService vectorMatchService;
    private final JsPropertyManager jsPropertyManager;
    private ScheduledExecutorService executor;

    public VectorMatchBackfillScheduler(JobPostingRepository repository,
                                         JobSearcherProperties properties,
                                         VectorMatchService vectorMatchService,
                                         JsPropertyManager jsPropertyManager) {
        this.repository = repository;
        this.properties = properties;
        this.vectorMatchService = vectorMatchService;
        this.jsPropertyManager = jsPropertyManager;
    }

    @PostConstruct
    void start() {
        ThreadFactory idleThreadFactory = runnable -> {
            Thread thread = new Thread(runnable, "vector-match-backfill");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        };
        executor = Executors.newSingleThreadScheduledExecutor(idleThreadFactory);
        long interval = Math.max(1_000L, properties.getVectorMatchBackfill().getInterval());
        executor.scheduleWithFixedDelay(this::tick, interval, interval, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void shutdown() {
        if (executor == null) return;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void tick() {
        try {
            JobSearcherProperties.VectorMatchBackfill config = properties.getVectorMatchBackfill();
            if (!config.isEnabled() || !isParseScoreEnabled()) return;

            LocalDateTime retryBefore = LocalDateTime.now().minus(java.time.Duration.ofMillis(config.getRetryAfter()));
            List<JobPosting> batch = repository.findUnscoredForVectorMatch(retryBefore, PageRequest.of(0, 1));
            if (batch.isEmpty()) return;

            String jobId = batch.get(0).getJobId();
            try {
                vectorMatchService.scoreJob(jobId);
            } catch (VectorMatchService.NotComputable e) {
                log.debug("VectorMatchBackfill: skipping job {} ({})", jobId, e.getMessage());
            }
        } catch (Exception e) {
            log.warn("VectorMatchBackfill: tick failed: {}", e.toString());
        }
    }

    private boolean isParseScoreEnabled() {
        return jsPropertyManager.findById(PARSE_SCORE_KEY)
                .map(JsProperty::getValue)
                .map(v -> !"false".equals(v))
                .orElse(true);
    }
}
