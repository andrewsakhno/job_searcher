package com.jobsearcher.web;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.repository.StagingJobRepository;
import com.jobsearcher.scraper.JobScraper;
import com.jobsearcher.service.JobSearchAgentService;
import com.jobsearcher.service.VacancySpecService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/jobs")
public class JobApiController {

    private final JobSearchAgentService agentService;
    private final JobPostingRepository repository;
    private final VacancySpecService specService;
    private final StagingJobRepository stagingRepository;
    private final List<JobScraper> scrapers;

    public JobApiController(JobSearchAgentService agentService,
                            JobPostingRepository repository,
                            VacancySpecService specService,
                            StagingJobRepository stagingRepository,
                            List<JobScraper> scrapers) {
        this.agentService = agentService;
        this.repository = repository;
        this.specService = specService;
        this.stagingRepository = stagingRepository;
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

    @GetMapping("/new-count")
    public Map<String, Long> newCount(
            @RequestParam long since,
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "false") boolean smartFilter,
            @RequestParam(name = "locations", required = false) List<String> locations,
            @RequestParam(name = "companies", required = false) List<String> companies,
            @RequestParam(name = "skills",    required = false) List<String> skills,
            @RequestParam(name = "sources",   required = false) List<String> sources
    ) {
        long count = repository.count(specService.buildWithSince(
                keyword, smartFilter, since, locations, companies, skills, sources));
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
