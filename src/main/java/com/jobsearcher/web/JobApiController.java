package com.jobsearcher.web;

import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.SearchRunManager;
import com.jobsearcher.manager.StagingJobManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.scraper.JobScraper;
import com.jobsearcher.service.JobSearchAgentService;
import com.jobsearcher.service.VacancySpecService;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;


@RestController
@RequestMapping("/api/jobs")
public class JobApiController {

    private static final DateTimeFormatter LAST_RUN_FMT = DateTimeFormatter.ofPattern("dd/MM-HH:mm");

    private final JobSearchAgentService agentService;
    private final JobPostingManager jobPostingManager;
    private final VacancySpecService specService;
    private final StagingJobManager stagingJobManager;
    private final SearchRunManager searchRunManager;
    private final FilterStateManager filterStateManager;
    private final JsPropertyManager jsPropertyManager;
    private final List<JobScraper> scrapers;

    public JobApiController(JobSearchAgentService agentService,
                            JobPostingManager jobPostingManager,
                            VacancySpecService specService,
                            StagingJobManager stagingJobManager,
                            SearchRunManager searchRunManager,
                            FilterStateManager filterStateManager,
                            JsPropertyManager jsPropertyManager,
                            List<JobScraper> scrapers) {
        this.agentService = agentService;
        this.jobPostingManager = jobPostingManager;
        this.specService = specService;
        this.stagingJobManager = stagingJobManager;
        this.searchRunManager = searchRunManager;
        this.filterStateManager = filterStateManager;
        this.jsPropertyManager = jsPropertyManager;
        this.scrapers = scrapers;
    }

    @PostMapping("/search")
    public Map<String, Object> triggerSearch() {
        var result = agentService.runSearch(true);
        return Map.of(
                "newJobs", result.newJobs(),
                "deletedJobs", result.deletedJobs(),
                "unknownLocations", result.unknownLocations()
        );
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
                keyword, since, locations, companies, titles, skills, sources,
                VacancySpecService.resolveActions(actions)));
        return Map.of("count", count);
    }

    @PatchMapping("/recruiter")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateRecruiter(@RequestParam String jobId, @RequestBody Map<String, String> body) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setRecruiter(body.get("recruiter"));
        jobPostingManager.save(job);
    }

    @PatchMapping("/apply")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void applyJob(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setAppliedAt(LocalDateTime.now());
        jobPostingManager.save(job);
    }

    @PostMapping("/dismiss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void dismissJob(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setDismissed(true);
        jobPostingManager.save(job);
    }

    @PostMapping("/compact")
    public Map<String, Object> compact(@RequestParam int days) {
        if (days < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be >= 1");

        FilterStateManager.AllFilterStates all = filterStateManager.loadAll();
        List<String> excludedCompanies = all.companiesValues().stream()
                .filter(v -> !all.companiesPreferred().getOrDefault(v, false)).toList();
        List<String> excludedLocations = all.locationsValues().stream()
                .filter(v -> !all.locationsPreferred().getOrDefault(v, false)).toList();
        List<String> excludedTitles = all.titlesValues().stream()
                .filter(v -> !all.titlesPreferred().getOrDefault(v, false)).toList();
        List<String> excludedSkills = all.skillsValues().stream()
                .filter(v -> !all.skillsPreferred().getOrDefault(v, false)).toList();

        Specification<JobPosting> spec = specService.buildExcludedOlderThan(
                LocalDateTime.now().minusDays(days),
                excludedCompanies, excludedLocations, excludedTitles, excludedSkills);

        int archived = jobPostingManager.compact(spec);
        jsPropertyManager.save(new JsProperty("compact_days", String.valueOf(days)));
        return Map.of("archived", archived);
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

        existing.setTitle(fresh.getTitle());
        if (fresh.getCompany() != null) existing.setCompany(fresh.getCompany());
        if (fresh.getSalary() != null)  existing.setSalary(fresh.getSalary());
        existing.setUrl(fresh.getUrl());
        if (fresh.getSkills() != null)  existing.setSkills(fresh.getSkills());
        if (fresh.getLocations() != null && !fresh.getLocations().isEmpty())
            existing.setLocations(fresh.getLocations());
        if (fresh.getDescription() != null) existing.setDescription(fresh.getDescription());
        if (fresh.getPostedAtLabel() != null) existing.setPostedAtLabel(fresh.getPostedAtLabel());

        return jobPostingManager.save(existing);
    }
}
