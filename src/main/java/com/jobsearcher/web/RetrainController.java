package com.jobsearcher.web;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.LlmTrainingExample;
import com.jobsearcher.service.RetrainService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Retrain modal's backend: capture a bad CV-match answer, have Gemini label it, then export every
 * labeled pair to the external fine-tuning script. Thin — all logic lives in {@link RetrainService}.
 * The `/api/retrain-config` pair is deliberately outside the `/api/retrain` mapping (it edits
 * `js_properties`, not examples), mirroring how other simple key-value settings are exposed.
 */
@RestController
public class RetrainController {

    private final RetrainService retrainService;
    private final JobPostingManager jobPostingManager;

    public RetrainController(RetrainService retrainService, JobPostingManager jobPostingManager) {
        this.retrainService = retrainService;
        this.jobPostingManager = jobPostingManager;
    }

    /** Captures the vacancy's last CV-match answer as a training example. 404 if the vacancy is unknown, 400 if it has never been scored (nothing to capture). */
    @PostMapping("/api/retrain/examples")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void captureExample(@RequestParam String jobId) {
        jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown jobId: " + jobId));

        retrainService.captureExample(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "This vacancy has no computed CV-match answer yet — score it first"));
    }

    /** Every captured example, newest first — the modal's list. Vacancy titles are joined in here (one lookup per row) so the frontend doesn't have to fan out to `/api/vacancies` per row. */
    @GetMapping("/api/retrain/examples")
    public List<Map<String, Object>> listExamples() {
        return retrainService.findAll().stream().map(this::toListDto).toList();
    }

    /** One example including both raw answers — for the modal's detail/compare view. */
    @GetMapping("/api/retrain/examples/{id}")
    public Map<String, Object> getExample(@PathVariable Long id) {
        return toDetailDto(retrainService.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
    }

    /**
     * Synchronously re-sends the example's prompt to Gemini and stores the answer as the ideal
     * completion. Takes as long as a Gemini call does (seconds, plus any rate-limit wait) — that is
     * expected, the frontend should show a spinner rather than poll.
     */
    @PostMapping("/api/retrain/examples/{id}/label")
    public Map<String, Object> labelExample(@PathVariable Long id) {
        try {
            return toDetailDto(retrainService.requestIdealAnswer(id)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
        } catch (ResponseStatusException e) {
            throw e;
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Gemini call failed: " + com.jobsearcher.service.RateLimiterService.responseBodyOrMessage(e));
        }
    }

    /**
     * Exports every LABELED example to JSONL and launches the training script, returning as soon as
     * the process is spawned (`{started: true, exampleCount}`) — progress and the final result are
     * polled from `/api/retrain/status`. A pre-flight failure is still 200 with `exitCode`/`error` in
     * the body, not an HTTP error; 409 is reserved for "a run is already active", which is a different
     * thing from a run that failed to launch.
     */
    @PostMapping("/api/retrain/run")
    public Map<String, Object> run() {
        try {
            return retrainService.startTraining();
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    /** Live state of the current (or last finished) training run — polled by the Retrain modal and the navbar badge. */
    @GetMapping("/api/retrain/status")
    public Map<String, Object> status() {
        return retrainService.getStatus();
    }

    @GetMapping("/api/retrain-config")
    public Map<String, String> getConfig() {
        return Map.of(
                "scriptPath", retrainService.getScriptPath(),
                "outputPath", retrainService.getOutputPath()
        );
    }

    @PutMapping("/api/retrain-config")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveConfig(@RequestBody Map<String, String> body) {
        retrainService.saveConfig(body.getOrDefault("scriptPath", ""), body.getOrDefault("outputPath", ""));
    }

    private Map<String, Object> toListDto(LlmTrainingExample example) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", example.getId());
        dto.put("jobId", example.getJobId());
        dto.put("jobTitle", jobPostingManager.findByJobId(example.getJobId())
                .map(JobPosting::getTitle).orElse(null));
        dto.put("status", example.getStatus());
        dto.put("badProvider", example.getBadProvider());
        dto.put("badModel", example.getBadModel());
        dto.put("createdAt", iso(example.getCreatedAt()));
        dto.put("labeledAt", iso(example.getLabeledAt()));
        return dto;
    }

    private Map<String, Object> toDetailDto(LlmTrainingExample example) {
        Map<String, Object> dto = toListDto(example);
        dto.put("prompt", example.getPrompt());
        dto.put("badResponseRaw", example.getBadResponseRaw());
        dto.put("idealProvider", example.getIdealProvider());
        dto.put("idealModel", example.getIdealModel());
        dto.put("idealResponseRaw", example.getIdealResponseRaw());
        return dto;
    }

    private String iso(LocalDateTime value) {
        return value == null ? null : value.toString();
    }
}
