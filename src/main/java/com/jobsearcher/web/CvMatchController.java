package com.jobsearcher.web;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.CvMatchService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/jobs/cv-match")
public class CvMatchController {

    private final JobPostingManager jobPostingManager;
    private final CvMatchService cvMatchService;

    public CvMatchController(JobPostingManager jobPostingManager, CvMatchService cvMatchService) {
        this.jobPostingManager = jobPostingManager;
        this.cvMatchService = cvMatchService;
    }

    @PostMapping
    public Map<String, Object> requestScore(@RequestParam String jobId) {
        jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));

        // Fire-and-forget: the refresh-before-score fetch and the Gemini call both happen
        // asynchronously in CvMatchService's queue worker, not on this request thread, so a
        // flaky/slow external fetch never surfaces as an error on the button click.
        cvMatchService.enqueue(jobId);
        return Map.of("queued", true);
    }

    @GetMapping("/queue")
    public List<CvMatchService.QueueItem> queueSnapshot() {
        return cvMatchService.queueSnapshot();
    }

    @PutMapping("/queue/paused")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setQueuePaused(@RequestBody Map<String, Boolean> body) {
        cvMatchService.setPaused(Boolean.TRUE.equals(body.get("paused")));
    }

    @DeleteMapping("/queue")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearQueue() {
        cvMatchService.clearQueue();
    }

    @GetMapping
    public Map<String, Object> status(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Map<String, Object> result = new java.util.HashMap<>();
        result.put("score", job.getCvMatchScore());
        result.put("matches", job.getCvMatchMatches());
        result.put("differences", job.getCvMatchDifferences());
        result.put("queued", cvMatchService.isQueued(jobId));
        return result;
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clear(@RequestParam String jobId) {
        cvMatchService.clear(jobId);
    }
}
