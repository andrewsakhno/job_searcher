package com.jobsearcher.web;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.service.JobSearchAgentService;
import com.jobsearcher.service.VacancySpecService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/api/jobs")
public class JobApiController {

    private final JobSearchAgentService agentService;
    private final JobPostingRepository repository;
    private final VacancySpecService specService;

    public JobApiController(JobSearchAgentService agentService,
                            JobPostingRepository repository,
                            VacancySpecService specService) {
        this.agentService = agentService;
        this.repository = repository;
        this.specService = specService;
    }

    @PostMapping("/search")
    public Map<String, Integer> triggerSearch() {
        int newJobs = agentService.runSearch();
        return Map.of("newJobs", newJobs);
    }

    @GetMapping("/new-count")
    public Map<String, Long> newCount(
            @RequestParam long since,
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "false") boolean smartFilter
    ) {
        long count = repository.count(specService.buildWithSince(keyword, smartFilter, since));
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
