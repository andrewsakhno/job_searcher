package com.jobsearcher.web;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.repository.SearchRunRepository;
import com.jobsearcher.repository.StagingJobRepository;
import com.jobsearcher.scraper.JobScraper;
import com.jobsearcher.service.JobSearchAgentService;
import com.jobsearcher.service.VacancySpecService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/jobs")
public class JobApiController {

    private static final DateTimeFormatter LAST_RUN_FMT = DateTimeFormatter.ofPattern("dd/MM-HH:mm");

    private final JobSearchAgentService agentService;
    private final JobPostingRepository repository;
    private final VacancySpecService specService;
    private final StagingJobRepository stagingRepository;
    private final SearchRunRepository searchRunRepository;
    private final List<JobScraper> scrapers;

    public JobApiController(JobSearchAgentService agentService,
                            JobPostingRepository repository,
                            VacancySpecService specService,
                            StagingJobRepository stagingRepository,
                            SearchRunRepository searchRunRepository,
                            List<JobScraper> scrapers) {
        this.agentService = agentService;
        this.repository = repository;
        this.specService = specService;
        this.stagingRepository = stagingRepository;
        this.searchRunRepository = searchRunRepository;
        this.scrapers = scrapers;
    }

    @PostMapping("/search")
    public Map<String, Integer> triggerSearch() {
        int newJobs = agentService.runSearch();
        return Map.of("newJobs", newJobs);
    }

    @GetMapping("/unprocessed")
    public List<Map<String, Object>> unprocessed() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JobScraper s : scrapers) {
            long c = stagingRepository.count(s.getKey());
            if (c > 0) out.add(Map.of("scraper", s.getName(), "count", c));
        }
        return out;
    }

    @GetMapping("/last-run")
    public Map<String, String> lastRun() {
        return searchRunRepository.findTopByOrderByRunAtDesc()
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
        long count = repository.count(specService.buildWithSince(
                keyword, since, locations, companies, titles, skills, sources,
                VacancySpecService.resolveActions(actions)));
        return Map.of("count", count);
    }

    @PatchMapping("/recruiter")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateRecruiter(@RequestParam String jobId, @RequestBody Map<String, String> body) {
        JobPosting job = repository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setRecruiter(body.get("recruiter"));
        repository.save(job);
    }

    @PatchMapping("/apply")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void applyJob(@RequestParam String jobId) {
        JobPosting job = repository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setApplied(true);
        repository.save(job);
    }

    @PostMapping("/dismiss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void dismissJob(@RequestParam String jobId) {
        JobPosting job = repository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        job.setDismissed(true);
        repository.save(job);
    }
}
