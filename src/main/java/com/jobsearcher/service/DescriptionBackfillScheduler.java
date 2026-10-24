package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.LinkStatus;
import com.jobsearcher.repository.JobPostingRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Idle-priority trickle that fills in descriptions for vacancies stored without one — most listing
 * scrapes (e.g. ITDS Polska, JustJoinIt) only carry card-summary data, and the text otherwise arrives
 * only when some flow happens to call {@link VacancyDescriptionRefresher#ensureDescription} on demand.
 *
 * <p>Structural twin of {@link VectorMatchBackfillScheduler}: one job per tick on its own
 * {@link Thread#MIN_PRIORITY} daemon thread, since every attempt is a live fetch of a source site and
 * a burst risks tripping its rate limiting. Each attempt stamps {@code description_fetch_attempted_at}
 * whatever the outcome, so a source that never yields a description is only retried after
 * {@code retryAfter} — see {@code job-searcher.description-backfill.*}
 * ({@link JobSearcherProperties.DescriptionBackfill}).
 */
@Service
public class DescriptionBackfillScheduler {

    private static final Logger log = LoggerFactory.getLogger(DescriptionBackfillScheduler.class);
    private static final List<LinkStatus> DEAD_LINK_STATUSES = List.of(LinkStatus.GONE, LinkStatus.CLOSED);

    private final JobPostingRepository repository;
    private final JobPostingManager jobPostingManager;
    private final JobSearcherProperties properties;
    private final VacancyDescriptionRefresher descriptionRefresher;
    private ScheduledExecutorService executor;

    public DescriptionBackfillScheduler(JobPostingRepository repository,
                                        JobPostingManager jobPostingManager,
                                        JobSearcherProperties properties,
                                        VacancyDescriptionRefresher descriptionRefresher) {
        this.repository = repository;
        this.jobPostingManager = jobPostingManager;
        this.properties = properties;
        this.descriptionRefresher = descriptionRefresher;
    }

    @PostConstruct
    void start() {
        ThreadFactory idleThreadFactory = runnable -> {
            Thread thread = new Thread(runnable, "description-backfill");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        };
        executor = Executors.newSingleThreadScheduledExecutor(idleThreadFactory);
        long interval = Math.max(1_000L, properties.getDescriptionBackfill().getInterval());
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
            JobSearcherProperties.DescriptionBackfill config = properties.getDescriptionBackfill();
            if (!config.isEnabled()) return;

            LocalDateTime retryBefore = LocalDateTime.now().minus(Duration.ofMillis(config.getRetryAfter()));
            List<JobPosting> batch = repository.findMissingDescription(DEAD_LINK_STATUSES, retryBefore, PageRequest.of(0, 1));
            if (batch.isEmpty()) return;

            JobPosting job = descriptionRefresher.ensureDescription(batch.get(0));
            job.setDescriptionFetchAttemptedAt(LocalDateTime.now());
            jobPostingManager.save(job);

            boolean filled = job.getDescription() != null && !job.getDescription().isBlank();
            log.debug("DescriptionBackfill: job {} ({}) — description {}",
                    job.getJobId(), job.getSource(), filled ? "filled" : "still missing");
        } catch (Exception e) {
            log.warn("DescriptionBackfill: tick failed: {}", e.toString());
        }
    }
}
