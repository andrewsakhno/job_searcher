package com.jobsearcher.web;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.service.JobSearchAgentService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/api/jobs")
public class JobApiController {

    private final JobSearchAgentService agentService;
    private final JobPostingRepository repository;

    public JobApiController(JobSearchAgentService agentService, JobPostingRepository repository) {
        this.agentService = agentService;
        this.repository = repository;
    }

    @PostMapping("/search")
    public Map<String, Integer> triggerSearch() {
        int newJobs = agentService.runSearch();
        return Map.of("newJobs", newJobs);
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
