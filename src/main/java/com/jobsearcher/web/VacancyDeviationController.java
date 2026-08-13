package com.jobsearcher.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.VacancyDeviationService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * Backs the "deviation score" pill in the vacancies table's Company column — how much the current
 * vacancy differs from the candidate's own prior application(s) at the same company. Structural
 * twin of {@link CvMatchController}, minus the manual/pasted-text variant and per-request model
 * override (see {@link VacancyDeviationService}).
 */
@RestController
@RequestMapping("/api/jobs/vacancy-deviation")
public class VacancyDeviationController {

    private final JobPostingManager jobPostingManager;
    private final VacancyDeviationService vacancyDeviationService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public VacancyDeviationController(JobPostingManager jobPostingManager, VacancyDeviationService vacancyDeviationService) {
        this.jobPostingManager = jobPostingManager;
        this.vacancyDeviationService = vacancyDeviationService;
    }

    @PostMapping
    public Map<String, Object> requestDeviation(@RequestParam String jobId) {
        jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        vacancyDeviationService.enqueue(jobId);
        return Map.of("queued", true);
    }

    @GetMapping("/queue")
    public List<VacancyDeviationService.QueueItem> queueSnapshot() {
        return vacancyDeviationService.queueSnapshot();
    }

    @GetMapping
    public Map<String, Object> status(@RequestParam String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Map<String, Object> result = new java.util.HashMap<>();
        result.put("score", job.getDeviationScore());
        result.put("summary", job.getDeviationSummary());
        result.put("comparedToTitle", job.getDeviationComparedTitle());
        result.put("detail", parseDetail(job.getDeviationResultJson()));
        result.put("queued", vacancyDeviationService.isQueued(jobId));
        result.put("lastError", vacancyDeviationService.getLastError(jobId));
        return result;
    }

    private Object parseDetail(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clear(@RequestParam String jobId) {
        vacancyDeviationService.clear(jobId);
    }
}
