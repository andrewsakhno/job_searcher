package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.SearchRun;
import com.jobsearcher.model.Skill;
import com.jobsearcher.repository.ArchivedJobPostingRepository;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.repository.SearchRunRepository;
import com.jobsearcher.repository.StagingJobRepository;
import com.jobsearcher.scraper.JobScraper;
import com.jobsearcher.util.UrlCanonicalizer;
import java.util.Set;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class JobSearchAgentService {

    public record SearchResult(int newJobs, int deletedJobs, Set<String> unknownLocations,
                                List<JobPosting> newlySavedJobs) {}

    private static final Logger log = LoggerFactory.getLogger(JobSearchAgentService.class);

    private final List<JobScraper> scrapers;
    private final JobPostingRepository repository;
    private final ArchivedJobPostingRepository archivedRepository;
    private final SearchRunRepository searchRunRepository;
    private final StagingJobRepository stagingRepository;
    private final TelegramNotificationService telegramService;
    private final JobSearcherProperties properties;
    private final LocationNormalizationService locationNormalizationService;
    private final SkillCanonicalizationService skillCanonicalizationService;

    public JobSearchAgentService(List<JobScraper> scrapers,
                                 JobPostingRepository repository,
                                 ArchivedJobPostingRepository archivedRepository,
                                 SearchRunRepository searchRunRepository,
                                 StagingJobRepository stagingRepository,
                                 TelegramNotificationService telegramService,
                                 JobSearcherProperties properties,
                                 LocationNormalizationService locationNormalizationService,
                                 SkillCanonicalizationService skillCanonicalizationService) {
        this.scrapers = scrapers;
        this.repository = repository;
        this.archivedRepository = archivedRepository;
        this.searchRunRepository = searchRunRepository;
        this.stagingRepository = stagingRepository;
        this.telegramService = telegramService;
        this.properties = properties;
        this.locationNormalizationService = locationNormalizationService;
        this.skillCanonicalizationService = skillCanonicalizationService;
    }

    @PostConstruct
    public void init() {
        for (JobScraper s : scrapers) {
            stagingRepository.ensureTable(s.getKey());
        }
        log.info("JobSearchAgent ready: {} scrapers", scrapers.size());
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
        runSearch(false);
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
            runSearch(false);
        } else {
            log.debug("Last search run was {} ms ago, below threshold {} ms, skipping.",
                    timeSinceLastRun.toMillis(), thresholdMs);
        }
    }

    public SearchResult runSearch() {
        return runSearch(false);
    }

    /**
     * Runs one search cycle:
     * <ol>
     *   <li>Fan-out: every scraper fetches into its own staging table, one scraper at a time —
     *       sequential on purpose, so a full cycle never opens dozens of scrapers' worth of
     *       concurrent outbound connections at once and starves other outbound calls sharing the
     *       same egress (e.g. an LLM request queued around the same time).</li>
     *   <li>Drain: staging tables are read sequentially, filtered, deduped,
     *       saved into {@code job_postings}, then truncated.</li>
     *   <li>Cleanup (optional): physically deletes job_postings older than the configured
     *       retention period (including their vacancy_skills / vacancy_locations rows).</li>
     * </ol>
     */
    public SearchResult runSearch(boolean withCleanup) {
        log.info("Starting sequential job search cycle.");

        LocalDateTime runAt = LocalDateTime.now();

        for (JobScraper scraper : scrapers) {
            runOne(scraper, runAt);
        }

        List<JobPosting> newlySavedJobs = new ArrayList<>();
        int newJobs = drainStaging(newlySavedJobs);
        Set<String> unknownLocations = locationNormalizationService.drainUnknown();

        int deletedJobs = 0;
        if (withCleanup && properties.getCleanup().isEnabled()) {
            int retentionDays = properties.getCleanup().getRetentionDays();
            LocalDateTime cutoff = LocalDateTime.now().minus(retentionDays, ChronoUnit.DAYS);
            deletedJobs = repository.deleteOlderThan(cutoff);
            log.info("Cleanup: deleted {} job_postings older than {} days.", deletedJobs, retentionDays);
        }

        return new SearchResult(newJobs, deletedJobs, unknownLocations, newlySavedJobs);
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

    private int drainStaging(List<JobPosting> newlySavedJobs) {
        AtomicInteger savedTotal = new AtomicInteger();
        int candidatesTotal = 0;

        // Loaded once per drain cycle (not per job) and grows in place as new spellings/skills are
        // seen, so every job in this batch converges on the same skill row / role casing.
        Map<String, Skill> skillCache = skillCanonicalizationService.loadSkillCache();
        Map<String, String> canonicalRoles = skillCanonicalizationService.loadCanonicalRoles();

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

            List<String> stagingIds = jobs.stream().map(JobPosting::getJobId).toList();
            Set<String> existingIds = new HashSet<>(repository.findExistingIds(stagingIds));
            existingIds.addAll(archivedRepository.findExistingIds(stagingIds));

            int savedFromThis = 0;
            for (JobPosting job : jobs) {
                job.setSkillEntities(skillCanonicalizationService.resolveSkills(job.getSkills(), skillCache));
                job.setRoles(skillCanonicalizationService.canonicalize(job.getRoles(), canonicalRoles));
                if (existingIds.contains(job.getJobId())) {
                    if (job.getSkills() != null && !job.getSkills().isBlank()) {
                        repository.updateSkillsIfMissing(job.getJobId(), job.getSkills());
                    }
                    if (job.getRoles() != null && !job.getRoles().isBlank()) {
                        repository.updateRolesIfMissing(job.getJobId(), job.getRoles());
                    }
                    continue;
                }
                if (job.getUrl() != null && !job.getUrl().isBlank()) {
                    resolveDuplicateOf(job).ifPresent(job::setDuplicateOf);
                }
                try {
                    repository.save(job);
                } catch (Exception e) {
                    log.error("[{}] failed to save job {}, skipping: {}", name, job.getJobId(), e.getMessage());
                    continue;
                }
                telegramService.sendJobNotification(job);
                newlySavedJobs.add(job);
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

    /**
     * Two-step cross-source duplicate check: {@code findUrlCandidatesByHostPath} pulls a cheap,
     * host+path-only candidate set from the DB, then each candidate's full URL is re-verified via
     * {@link UrlCanonicalizer#canonicalize} — which keeps job-identifying query parameters (e.g.
     * Greenhouse's {@code gh_jid}) and only strips known tracking noise — before it's trusted as an
     * actual match. Ambiguous results (more than one candidate surviving canonicalization) are left
     * unset rather than guessed at: that only happens when the origin site's URLs don't actually
     * distinguish the postings either, so picking one would just relocate the false positive instead
     * of fixing it.
     */
    private java.util.Optional<String> resolveDuplicateOf(JobPosting job) {
        String hostPathKey = UrlCanonicalizer.hostPathKey(job.getUrl());
        List<JobPostingRepository.UrlCandidate> candidates =
                repository.findUrlCandidatesByHostPath(hostPathKey, job.getJobId());
        if (candidates.isEmpty()) return java.util.Optional.empty();

        String myCanonical = UrlCanonicalizer.canonicalize(job.getUrl());
        List<String> exactMatches = candidates.stream()
                .filter(c -> myCanonical.equals(UrlCanonicalizer.canonicalize(c.getUrl())))
                .map(JobPostingRepository.UrlCandidate::getJobId)
                .toList();

        if (exactMatches.size() > 1) {
            log.warn("Ambiguous duplicate match for {} ({}): candidates {} — skipping auto-dedup",
                    job.getJobId(), myCanonical, exactMatches);
            return java.util.Optional.empty();
        }
        return exactMatches.stream().findFirst();
    }
}
