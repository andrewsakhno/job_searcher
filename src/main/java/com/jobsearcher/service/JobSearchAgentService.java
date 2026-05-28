package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.SearchRun;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.repository.SearchRunRepository;
import com.jobsearcher.repository.StagingJobRepository;
import com.jobsearcher.scraper.JobScraper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class JobSearchAgentService {

    private static final Logger log = LoggerFactory.getLogger(JobSearchAgentService.class);

    private final List<JobScraper> scrapers;
    private final JobPostingRepository repository;
    private final SearchRunRepository searchRunRepository;
    private final StagingJobRepository stagingRepository;
    private final TelegramNotificationService telegramService;
    private final JobSearcherProperties properties;
    private final JobFilterService jobFilterService;

    private ExecutorService executor;

    public JobSearchAgentService(List<JobScraper> scrapers,
                                 JobPostingRepository repository,
                                 SearchRunRepository searchRunRepository,
                                 StagingJobRepository stagingRepository,
                                 TelegramNotificationService telegramService,
                                 JobSearcherProperties properties,
                                 JobFilterService jobFilterService) {
        this.scrapers = scrapers;
        this.repository = repository;
        this.searchRunRepository = searchRunRepository;
        this.stagingRepository = stagingRepository;
        this.telegramService = telegramService;
        this.properties = properties;
        this.jobFilterService = jobFilterService;
    }

    @PostConstruct
    public void init() {
        for (JobScraper s : scrapers) {
            stagingRepository.ensureTable(s.getKey());
        }
        int poolSize = Math.max(1, scrapers.size());
        this.executor = Executors.newFixedThreadPool(poolSize, r -> {
            Thread t = new Thread(r, "scraper-worker");
            t.setDaemon(true);
            return t;
        });
        log.info("JobSearchAgent ready: {} scrapers, pool size {}", scrapers.size(), poolSize);
    }

    @PreDestroy
    public void shutdown() {
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    @Scheduled(
            fixedDelayString = "${job-searcher.schedule.fixed-delay:3600000}",
            initialDelay = 10_000
    )
    public void executeSearchCycle() {
        if (!properties.getSchedule().isEnabled()) {
            log.debug("Scheduled search is disabled, skipping.");
            return;
        }
        runSearch();
    }

    @Scheduled(
            fixedDelayString = "${job-searcher.schedule.auto-check-interval:1800000}",
            initialDelay = 30_000
    )
    public void autoCheckAndRunIfNeeded() {
        if (!properties.getSchedule().isEnabled()) {
            return;
        }
        var lastRun = searchRunRepository.findTopByOrderByRunAtDesc();
        if (lastRun.isEmpty()) {
            log.debug("No previous search runs found, skipping auto-check.");
            return;
        }
        Duration timeSinceLastRun = Duration.between(lastRun.get().getRunAt(), LocalDateTime.now());
        long thresholdMs = properties.getSchedule().getLastRunThreshold();
        if (timeSinceLastRun.toMillis() > thresholdMs) {
            log.info("Last search run was {} ms ago (threshold: {} ms), triggering auto-search.",
                    timeSinceLastRun.toMillis(), thresholdMs);
            runSearch();
        } else {
            log.debug("Last search run was {} ms ago, below threshold {} ms, skipping.",
                    timeSinceLastRun.toMillis(), thresholdMs);
        }
    }

    /**
     * Runs one search cycle:
     * <ol>
     *   <li>Fan-out: every scraper fetches into its own staging table in parallel.</li>
     *   <li>Drain: staging tables are read sequentially, filtered, deduped,
     *       saved into {@code job_postings}, then truncated.</li>
     * </ol>
     * Leftover rows in a staging table from a previously-crashed cycle are
     * picked up by the next drain — so the next run heals itself.
     */
    public int runSearch() {
        log.info("Starting parallel job search cycle. Filter: \"{}\"",
                properties.getSearch().getFilter());

        LocalDateTime runAt = LocalDateTime.now();

        List<CompletableFuture<Void>> futures = scrapers.stream()
                .map(scraper -> CompletableFuture.runAsync(() -> runOne(scraper, runAt), executor))
                .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        return drainStaging();
    }

    private void runOne(JobScraper scraper, LocalDateTime runAt) {
        String name = scraper.getName();
        String key  = scraper.getKey();
        try {
            long preExisting = stagingRepository.count(key);
            if (preExisting > 0) {
                log.info("[{}] staging already has {} unprocessed job(s) from a previous run",
                        name, preExisting);
            }
            List<JobPosting> jobs = scraper.fetchJobs();
            searchRunRepository.save(new SearchRun(name, runAt, jobs.size()));
            stagingRepository.insertAll(key, jobs);
            log.info("[{}] fetched {} jobs into staging (now {} rows)",
                    name, jobs.size(), preExisting + jobs.size());
        } catch (Exception e) {
            log.error("[{}] scraper failed: {}", name, e.getMessage(), e);
        }
    }

    private int drainStaging() {
        AtomicInteger savedTotal = new AtomicInteger();
        int candidatesTotal = 0;

        for (JobScraper scraper : scrapers) {
            String key  = scraper.getKey();
            String name = scraper.getName();

            List<JobPosting> jobs;
            try {
                jobs = stagingRepository.readAll(key);
            } catch (Exception e) {
                log.error("[{}] failed to read staging table: {}", name, e.getMessage());
                continue;
            }
            if (jobs.isEmpty()) continue;
            candidatesTotal += jobs.size();

            List<JobPosting> filtered = jobFilterService.filterAll(jobs, name);
            int savedFromThis = 0;
            for (JobPosting job : filtered) {
                if (repository.existsById(job.getJobId())) {
                    if (job.getSkills() != null && !job.getSkills().isBlank()) {
                        repository.updateSkillsIfMissing(job.getJobId(), job.getSkills());
                    }
                    continue;
                }
                if (job.getTitle() != null && !job.getTitle().isBlank()
                        && job.getCompany() != null && !job.getCompany().isBlank()) {
                    repository.findPrimaryId(job.getTitle(), job.getCompany(), job.getJobId())
                            .ifPresent(job::setDuplicateOf);
                }
                repository.save(job);
                telegramService.sendJobNotification(job);
                savedFromThis++;
            }
            savedTotal.addAndGet(savedFromThis);

            try {
                stagingRepository.truncate(key);
            } catch (Exception e) {
                log.error("[{}] failed to truncate staging table — leftover {} row(s) will surface as unprocessed: {}",
                        name, jobs.size(), e.getMessage());
            }
            log.info("[{}] drained {}/{} into main table", name, savedFromThis, jobs.size());
        }

        log.info("Cycle complete. {} candidates across staging, {} new saved.",
                candidatesTotal, savedTotal.get());
        return savedTotal.get();
    }
}
