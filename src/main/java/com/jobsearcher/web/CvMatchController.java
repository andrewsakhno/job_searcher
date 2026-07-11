package com.jobsearcher.web;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.CvMatchService;
import com.jobsearcher.service.RateLimiterService;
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
    private final RateLimiterService rateLimiterService;

    public CvMatchController(JobPostingManager jobPostingManager, CvMatchService cvMatchService, RateLimiterService rateLimiterService) {
        this.jobPostingManager = jobPostingManager;
        this.cvMatchService = cvMatchService;
        this.rateLimiterService = rateLimiterService;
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

    /**
     * Polled by the `/vacancies` page (every 3s, alongside the queue summary) to show a red banner
     * while every configured Gemini model is out of quota. {@code untilEpochMillis} is 0 when
     * {@code exhausted} is false.
     */
    @GetMapping("/rate-limit-status")
    public Map<String, Object> rateLimitStatus() {
        return Map.of(
                "exhausted", rateLimiterService.isQuotaExhausted(),
                "untilEpochMillis", rateLimiterService.getQuotaExhaustedUntilMillis()
        );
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
        // Reason the last computation attempt failed/was skipped (null if none, or it since succeeded) —
        // lets the frontend show *why* a job left the queue without a score instead of silently
        // reverting to "not scored yet" as if nothing had been attempted.
        result.put("lastError", cvMatchService.getLastError(jobId));
        return result;
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clear(@RequestParam String jobId) {
        cvMatchService.clear(jobId);
    }
}
