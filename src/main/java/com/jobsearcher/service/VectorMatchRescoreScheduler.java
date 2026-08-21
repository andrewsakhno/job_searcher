package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.JobPostingRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Periodically refreshes {@code cv_match_vector_*} rows scored under an older
 * {@link VectorMatchService#ALGO_VERSION} (matching-logic or alias-list change) — see
 * {@code JobPostingRepository#findStaleVectorMatchScores}. {@link VectorMatchService#scoreJob} is
 * already synchronous/cheap (cached embeddings, no LLM generation call), so this mirrors
 * {@link LinkCheckerService}'s batch-sweep + one-virtual-thread-per-row shape rather than riding
 * {@code RateLimiterService}'s queue.
 */
@Service
public class VectorMatchRescoreScheduler {

    private static final Logger log = LoggerFactory.getLogger(VectorMatchRescoreScheduler.class);

    private final JobPostingRepository repository;
    private final JobSearcherProperties properties;
    private final VectorMatchService vectorMatchService;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public VectorMatchRescoreScheduler(JobPostingRepository repository,
                                        JobSearcherProperties properties,
                                        VectorMatchService vectorMatchService) {
        this.repository = repository;
        this.properties = properties;
        this.vectorMatchService = vectorMatchService;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Scheduled(fixedDelayString = "${job-searcher.vector-match-rescore.interval:300000}", initialDelay = 60_000)
    public void rescoreBatch() {
        JobSearcherProperties.VectorMatchRescore config = properties.getVectorMatchRescore();
        if (!config.isEnabled()) return;

        Pageable pageable = PageRequest.of(0, Math.max(1, config.getBatchSize()));
        List<JobPosting> batch = repository.findStaleVectorMatchScores(VectorMatchService.ALGO_VERSION, pageable);
        if (batch.isEmpty()) return;

        log.info("VectorMatchRescore: rescoring {} stale row(s)", batch.size());
        List<CompletableFuture<Void>> futures = batch.stream()
                .map(job -> CompletableFuture.runAsync(() -> rescoreOne(job), executor))
                .toList();
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
    }

    private void rescoreOne(JobPosting job) {
        try {
            vectorMatchService.scoreJob(job.getJobId());
        } catch (VectorMatchService.NotComputable e) {
            log.debug("VectorMatchRescore: skipping job {} ({})", job.getJobId(), e.getMessage());
        } catch (Exception e) {
            log.warn("VectorMatchRescore: failed to rescore job {}: {}", job.getJobId(), e.toString());
        }
    }
}
