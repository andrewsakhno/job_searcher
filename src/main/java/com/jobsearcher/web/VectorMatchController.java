package com.jobsearcher.web;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.VectorMatchService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * {@link VectorMatchService}'s HTTP surface — the free, LLM-generation-free % match, structural sibling
 * of {@link CvMatchController} but synchronous throughout: no queue, no polling, since only cached
 * embeddings are involved, never an LLM generation call.
 */
@RestController
@RequestMapping("/api/jobs/cv-match-vector")
public class VectorMatchController {

    private final JobPostingManager jobPostingManager;
    private final VectorMatchService vectorMatchService;

    public VectorMatchController(JobPostingManager jobPostingManager, VectorMatchService vectorMatchService) {
        this.jobPostingManager = jobPostingManager;
        this.vectorMatchService = vectorMatchService;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> requestScore(@RequestParam String jobId) {
        try {
            VectorMatchService.VectorMatchResult result = vectorMatchService.scoreJob(jobId);
            return ResponseEntity.ok(resultJson(result));
        } catch (VectorMatchService.NotComputable e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/manual")
    public ResponseEntity<Map<String, Object>> requestScoreManual(@RequestBody Map<String, String> body) {
        try {
            VectorMatchService.VectorMatchResult result = vectorMatchService.scoreManual(body.get("description"));
            return ResponseEntity.ok(resultJson(result));
        } catch (VectorMatchService.NotComputable e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping
    public Map<String, Object> status(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Map<String, Object> result = new java.util.HashMap<>();
        result.put("score", job.getCvMatchVectorScore());
        result.put("missingSkills", job.getCvMatchVectorMissingSkills());
        result.put("computedAt", job.getCvMatchVectorComputedAt());
        return result;
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clear(@RequestParam String jobId) {
        vectorMatchService.clear(jobId);
    }

    private static Map<String, Object> resultJson(VectorMatchService.VectorMatchResult result) {
        return Map.of(
                "score", result.score(),
                "matchedSkills", result.matchedSkills(),
                "missingSkills", result.missingSkills()
        );
    }
}
