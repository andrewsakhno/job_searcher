package com.jobsearcher.web;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.CvMatchService;
import com.jobsearcher.service.RateLimiterService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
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
        cvMatchService.enqueue(jobId, "webapp:CvMatchController#requestScore (per-vacancy Score button)");
        return Map.of("queued", true);
    }

    /**
     * Manual analogue of {@link #requestScore}: scores a pasted vacancy description instead of a
     * stored job — the "Check skills" button on the manual CV-generate modal ({@code /vacancies},
     * "Generate CV from pasted vacancy text", see {@code cv-generate-manual.js}). Not tied to any
     * jobId — the client polls {@link #pollManual}, whose {@code DONE} body carries
     * {@code score}/{@code matches}/{@code differences}/{@code requiredSkills} directly (see
     * {@link CvMatchService#enqueueManual}) rather than being looked up afterward, since nothing is
     * persisted server-side. Only {@code differences} (required-but-unmatched skills) actually
     * drives the modal's pill area, but the rest are returned too for consistency with
     * {@link #status}'s shape.
     */
    @PostMapping("/manual")
    public ResponseEntity<Map<String, Object>> requestScoreManual(@RequestBody Map<String, String> body) {
        String description = body.get("description");
        if (description == null || description.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Vacancy description text is required"));
        }
        if (!rateLimiterService.getEngine().isConfigured()) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "Active LLM engine (" + rateLimiterService.getActiveProvider() + ") is not configured — see /llm-config"));
        }
        String id = cvMatchService.enqueueManual(description);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    @GetMapping("/manual/poll/{id}")
    public ResponseEntity<Map<String, Object>> pollManual(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> body = new HashMap<>();
                    body.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        body.putAll(r.result());
                    } else if (!"NEEDS_INPUT".equals(r.status())) {
                        body.put("error", r.error());
                    }
                    return ResponseEntity.ok(body);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    /** CV-match rows only, out of the shared LLM processing queue — see {@code LlmConfigController} for the full unified queue (every request type) and its pause/clear controls. */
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

    @GetMapping
    public Map<String, Object> status(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Map<String, Object> result = new java.util.HashMap<>();
        result.put("score", job.getCvMatchScore());
        result.put("matches", job.getCvMatchMatches());
        result.put("differences", job.getCvMatchDifferences());
        // Drives the modal's "Required skills" section, where each skill gets an "interview me about
        // this skill" button that files the answer into the knowledge bank (see cv-match.js).
        result.put("requiredSkills", job.getCvMatchRequiredSkills());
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
