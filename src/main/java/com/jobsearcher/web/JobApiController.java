package com.jobsearcher.web;

import com.jobsearcher.manager.AppliedVacancyManager;
import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.SearchRunManager;
import com.jobsearcher.manager.StagingJobManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.scraper.JobScraper;
import com.jobsearcher.service.JobSearchAgentService;
import com.jobsearcher.service.PreferredMatchService;
import com.jobsearcher.service.VacancySpecService;
import com.jobsearcher.service.VectorMatchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;


@RestController
@RequestMapping("/api/jobs")
public class JobApiController {

    private static final Logger log = LoggerFactory.getLogger(JobApiController.class);
    private static final DateTimeFormatter LAST_RUN_FMT = DateTimeFormatter.ofPattern("dd/MM-HH:mm");
    private static final String PARSE_SCORE_KEY = "parse_score_enabled";

    private final JobSearchAgentService agentService;
    private final JobPostingManager jobPostingManager;
    private final AppliedVacancyManager appliedVacancyManager;
    private final VacancySpecService specService;
    private final StagingJobManager stagingJobManager;
    private final SearchRunManager searchRunManager;
    private final JsPropertyManager jsPropertyManager;
    private final FilterStateManager filterStateManager;
    private final PreferredMatchService preferredMatchService;
    private final VectorMatchService vectorMatchService;
    private final List<JobScraper> scrapers;
    private final AtomicBoolean searchInProgress = new AtomicBoolean(false);

    public JobApiController(JobSearchAgentService agentService,
                            JobPostingManager jobPostingManager,
                            AppliedVacancyManager appliedVacancyManager,
                            VacancySpecService specService,
                            StagingJobManager stagingJobManager,
                            SearchRunManager searchRunManager,
                            JsPropertyManager jsPropertyManager,
                            FilterStateManager filterStateManager,
                            PreferredMatchService preferredMatchService,
                            VectorMatchService vectorMatchService,
                            List<JobScraper> scrapers) {
        this.agentService = agentService;
        this.jobPostingManager = jobPostingManager;
        this.appliedVacancyManager = appliedVacancyManager;
        this.specService = specService;
        this.stagingJobManager = stagingJobManager;
        this.searchRunManager = searchRunManager;
        this.jsPropertyManager = jsPropertyManager;
        this.filterStateManager = filterStateManager;
        this.preferredMatchService = preferredMatchService;
        this.vectorMatchService = vectorMatchService;
        this.scrapers = scrapers;
    }

    @PostMapping("/search")
    public ResponseEntity<Map<String, Object>> triggerSearch() {
        if (!searchInProgress.compareAndSet(false, true)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "Search already in progress"));
        }
        try {
            var result = agentService.runSearch(true);
            autoEnqueueMatchingScore(result.newlySavedJobs());
            return ResponseEntity.ok(Map.of(
                    "newJobs", result.newJobs(),
                    "deletedJobs", result.deletedJobs(),
                    "unknownLocations", result.unknownLocations()
            ));
        } finally {
            searchInProgress.set(false);
        }
    }

    // Lets /vacancies restore the searchBtn spinner on page load if a search
    // started before a navigation (or in another tab) is still running server-side.
    @GetMapping("/search-status")
    public Map<String, Object> searchStatus() {
        return Map.of("running", searchInProgress.get());
    }

    // If "parse score" is enabled, auto-score every newly discovered vacancy that matches at least
    // one preferred (Include) filter value via VectorMatchService's free, LLM-generation-free vector
    // match (synchronous, cached embeddings only) instead of queuing CvMatchService's LLM-based match.
    private void autoEnqueueMatchingScore(List<JobPosting> newlySavedJobs) {
        if (newlySavedJobs.isEmpty() || !isParseScoreEnabled()) return;
        FilterStateManager.AllFilterStates preferredFilters = filterStateManager.loadAll();
        for (JobPosting job : newlySavedJobs) {
            if (preferredMatchService.matchesAnyPreferred(job, preferredFilters)) {
                try {
                    vectorMatchService.scoreJob(job.getJobId());
                } catch (VectorMatchService.NotComputable e) {
                    log.debug("autoEnqueueMatchingScore: skipping vector match for job {} ({})", job.getJobId(), e.getMessage());
                }
            }
        }
    }

    private boolean isParseScoreEnabled() {
        return jsPropertyManager.findById(PARSE_SCORE_KEY)
                .map(JsProperty::getValue)
                .map(v -> !"false".equals(v))
                .orElse(true);
    }

    @GetMapping("/unprocessed")
    public List<Map<String, Object>> unprocessed() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JobScraper s : scrapers) {
            long c = stagingJobManager.count(s.getKey());
            if (c > 0) out.add(Map.of("scraper", s.getName(), "count", c));
        }
        return out;
    }

    @GetMapping("/last-run")
    public Map<String, String> lastRun() {
        return searchRunManager.findTopByOrderByRunAtDesc()
                .map(r -> Map.of("lastRun", r.getRunAt().format(LAST_RUN_FMT)))
                .orElse(Map.of());
    }

    @GetMapping("/new-count")
    public Map<String, Long> newCount(
            @RequestParam long since,
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(name = "locations", required = false) List<String> locations,
            @RequestParam(name = "companies", required = false) List<String> companies,
            @RequestParam(name = "titles",    required = false) List<String> titles,
            @RequestParam(name = "skills",    required = false) List<String> skills,
            @RequestParam(name = "sources",   required = false) List<String> sources,
            @RequestParam(name = "actions",   required = false) List<String> actions
    ) {
        long count = jobPostingManager.count(specService.buildWithSince(
                keyword, since, locations, companies, titles, skills, sources, null,
                VacancySpecService.resolveActions(actions)));
        return Map.of("count", count);
    }

    @PatchMapping("/recruiter")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateRecruiter(@RequestParam String jobId, @RequestBody Map<String, String> body) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setRecruiter(body.get("recruiter"));
        job.setLastModifiedAt(LocalDateTime.now());
        jobPostingManager.save(job);
    }

    @PatchMapping("/apply")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void applyJob(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setAppliedAt(LocalDateTime.now());
        job.setLastModifiedAt(LocalDateTime.now());
        jobPostingManager.save(job);
        appliedVacancyManager.recordApplication(job);
    }

    @PostMapping("/dismiss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void dismissJob(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setDismissed(true);
        if (job.isMarked()) {
            job.setMarked(false);
            job.setMarkedAt(LocalDateTime.now());
        }
        job.setLastModifiedAt(LocalDateTime.now());
        jobPostingManager.save(job);
    }

    @PatchMapping("/marked")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setMarked(@RequestParam String jobId, @RequestParam boolean marked) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setMarked(marked);
        job.setMarkedAt(LocalDateTime.now());
        job.setLastModifiedAt(LocalDateTime.now());
        jobPostingManager.save(job);
    }

    /** Clear-only: the "recommended" flag can only be set via the MCP {@code vacancy_set_recommended} tool. */
    @PatchMapping("/recommended/clear")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearRecommended(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setRecommended(false);
        job.setLastModifiedAt(LocalDateTime.now());
        jobPostingManager.save(job);
    }

    /** Step 1 of the "Flow" auto-apply button: remember the vacancy is being applied to before the extension does anything. */
    @PatchMapping("/flow/start")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void startFlow(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setFlowStartedAt(LocalDateTime.now());
        job.setFlowStatus("IN_PROGRESS");
        job.setLastModifiedAt(LocalDateTime.now());
        jobPostingManager.save(job);
    }

    /** Progress updates from the extension's flow orchestration ({@code IN_PROGRESS}/{@code NEEDS_INPUT}/{@code DONE}). */
    @PatchMapping("/flow/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setFlowStatus(@RequestParam String jobId, @RequestParam String status) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setFlowStatus(status);
        job.setLastModifiedAt(LocalDateTime.now());
        jobPostingManager.save(job);
    }

    @PostMapping("/compact")
    public Map<String, Object> compact(@RequestParam int days) {
        if (days < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be >= 1");
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        Specification<JobPosting> spec = (root, query, cb) -> cb.lessThan(root.get("discoveredAt"), cutoff);
        int archived = jobPostingManager.compact(spec);
        jsPropertyManager.save(new JsProperty("compact_days", String.valueOf(days)));
        return Map.of("archived", archived);
    }

    @PostMapping("/purge-archive")
    public Map<String, Object> purgeArchive(@RequestParam int days) {
        if (days < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be >= 1");
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        int purged = jobPostingManager.purgeArchived(cutoff);
        jsPropertyManager.save(new JsProperty("purge_archive_days", String.valueOf(days)));
        return Map.of("purged", purged);
    }

    /**
     * Candidates for manual review only — same company + same normalized title under different URLs
     * (likely reposts), not auto-merged. See {@code JobPostingRepository#findPossibleRepostDuplicates}.
     */
    @GetMapping("/possible-duplicates")
    public List<Map<String, Object>> possibleDuplicates() {
        return jobPostingManager.findPossibleRepostDuplicates().stream()
                .map(p -> Map.<String, Object>of(
                        "jobIdA", p.getJobIdA(),
                        "jobIdB", p.getJobIdB(),
                        "company", p.getCompany(),
                        "title", p.getTitle(),
                        "urlA", p.getUrlA(),
                        "urlB", p.getUrlB(),
                        "discoveredAtA", p.getDiscoveredAtA(),
                        "discoveredAtB", p.getDiscoveredAtB()))
                .toList();
    }

    @PostMapping("/refresh")
    public JobPosting refreshJob(@RequestParam String jobId, @RequestParam String url) {
        JobPosting existing = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));

        JobScraper scraper = scrapers.stream()
                .filter(s -> s.getName().equals(existing.getSource()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "No scraper for source: " + existing.getSource()));

        JobPosting fresh = scraper.fetchSingleJob(jobId, url)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED,
                        "Single-job refresh not supported for source: " + existing.getSource()));

        return jobPostingManager.refreshJobInPlace(existing, fresh);
    }
}
