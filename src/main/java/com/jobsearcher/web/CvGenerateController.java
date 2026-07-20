package com.jobsearcher.web;

import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.CvDocument;
import com.jobsearcher.service.CvGenerationService;
import com.jobsearcher.service.CvRenderService;
import com.jobsearcher.service.RateLimiterService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Vacancy-tailored CV generation (see {@link CvGenerationService}). Follows the translate flow:
 * {@code POST /api/cv-generate} validates and enqueues (202 + id), the client polls
 * {@code GET /api/cv-generate/poll/{id}}, then loads/edits the stored result via the
 * jobId-keyed endpoints. HTML and PDF are persisted on the row right after generation (and after
 * a JSON edit); the view/download endpoints serve the stored artifacts, falling back to an
 * on-demand render (with a backfill store) for rows generated before persistence existed.
 */
@Controller
public class CvGenerateController {

    private static final Logger log = LoggerFactory.getLogger(CvGenerateController.class);

    private final CvGenerationService generationService;
    private final CvRenderService renderService;
    private final GeneratedCvManager generatedCvManager;
    private final JobPostingManager jobPostingManager;
    private final RateLimiterService rateLimiterService;

    public CvGenerateController(CvGenerationService generationService,
                                CvRenderService renderService,
                                GeneratedCvManager generatedCvManager,
                                JobPostingManager jobPostingManager,
                                RateLimiterService rateLimiterService) {
        this.generationService = generationService;
        this.renderService = renderService;
        this.generatedCvManager = generatedCvManager;
        this.jobPostingManager = jobPostingManager;
        this.rateLimiterService = rateLimiterService;
    }

    @PostMapping("/api/cv-generate")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> generate(@RequestBody Map<String, String> body) {
        String jobId = body.get("jobId");
        String language = body.getOrDefault("language", "English");
        if (jobId == null || jobId.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "jobId is required"));
        }
        JobPosting job = jobPostingManager.findByJobId(jobId).orElse(null);
        if (job == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Vacancy not found: " + jobId));
        }
        if (job.getDescription() == null || job.getDescription().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Vacancy has no description — refresh it first"));
        }
        if (generationService.getMasterCv().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Master CV on /profile is empty — import or paste it first"));
        }
        if (!rateLimiterService.getEngine().isConfigured()) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "Active LLM engine (" + rateLimiterService.getActiveProvider() + ") is not configured — see /llm-config"));
        }
        String id = generationService.enqueue(jobId, language);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    /**
     * Manual analogue of {@link #generate}: generates a tailored CV from a pasted vacancy
     * description instead of a stored {@link JobPosting}. Not tied to any jobId — polled the same
     * way via {@link #poll}, but the {@code DONE} result carries {@code contentJson}/{@code html}
     * directly (see {@link CvGenerationService#enqueueManual}) rather than being looked up
     * afterward, since there is no {@code generated_cvs} row to look up.
     */
    @PostMapping("/api/cv-generate/manual")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> generateManual(@RequestBody Map<String, String> body) {
        String description = body.get("description");
        String language = body.getOrDefault("language", "English");
        if (description == null || description.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Vacancy description text is required"));
        }
        if (generationService.getMasterCv().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Master CV on /profile is empty — import or paste it first"));
        }
        if (!rateLimiterService.getEngine().isConfigured()) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "Active LLM engine (" + rateLimiterService.getActiveProvider() + ") is not configured — see /llm-config"));
        }
        String id = generationService.enqueueManual(description, language);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    /** Stateless PDF render for a manually-generated CV — takes the JSON straight from the poll result, nothing stored server-side. */
    @PostMapping("/api/cv-generate/manual/pdf")
    public ResponseEntity<byte[]> downloadManualPdf(@RequestBody Map<String, String> body) {
        String contentJson = body.get("contentJson");
        if (contentJson == null || contentJson.isBlank()) {
            return ResponseEntity.badRequest().body("contentJson is required".getBytes(StandardCharsets.UTF_8));
        }
        try {
            CvDocument doc = generationService.parse(contentJson);
            byte[] pdf = renderService.renderPdf(doc);
            String candidateName = doc.name();
            String vacancyTitle = doc.vacancyTitle();
            String filename = sanitizeFilename(
                    (candidateName == null || candidateName.isBlank() ? "CV" : candidateName)
                            + " - CV"
                            + (vacancyTitle == null || vacancyTitle.isBlank() ? "" : " (" + vacancyTitle + ")")
                            + ".pdf");
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentDisposition(ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build());
            return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
        } catch (Exception e) {
            log.warn("Failed to render manual generated CV PDF: {}", e.getMessage());
            return ResponseEntity.internalServerError()
                    .body(("Failed to render CV PDF: " + e.getMessage()).getBytes(StandardCharsets.UTF_8));
        }
    }

    @GetMapping("/api/cv-generate/poll/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> poll(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> body = new HashMap<>();
                    body.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        body.putAll(r.result());
                    } else {
                        body.put("error", r.error());
                    }
                    return ResponseEntity.ok(body);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    @GetMapping("/api/cv-generate")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> get(@RequestParam String jobId) {
        return generatedCvManager.findByJobId(jobId)
                .map(cv -> ResponseEntity.ok(meta(cv)))
                .orElse(ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No generated CV for " + jobId)));
    }

    @PutMapping("/api/cv-generate")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> update(@RequestParam String jobId, @RequestBody Map<String, String> body) {
        String contentJson = body.get("contentJson");
        if (contentJson == null || contentJson.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "contentJson is required"));
        }
        CvDocument doc;
        try {
            doc = generationService.parse(contentJson);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid CV JSON: " + e.getMessage()));
        }
        return generatedCvManager.updateContent(jobId, contentJson)
                .map(cv -> {
                    generationService.renderAndStore(jobId, doc);
                    return ResponseEntity.ok(meta(cv));
                })
                .orElse(ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No generated CV for " + jobId)));
    }

    @DeleteMapping("/api/cv-generate")
    @ResponseBody
    public ResponseEntity<Void> delete(@RequestParam String jobId) {
        generatedCvManager.deleteByJobId(jobId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/cv-generate/html")
    public ResponseEntity<String> viewHtml(@RequestParam String jobId) {
        GeneratedCv cv = generatedCvManager.findByJobId(jobId).orElse(null);
        if (cv == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("No generated CV for " + jobId);
        }
        if (cv.getHtmlText() != null && !cv.getHtmlText().isBlank()) {
            return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(cv.getHtmlText());
        }
        try {
            // Row predates HTML/PDF persistence — render once and backfill the stored pair.
            CvDocument doc = generationService.parse(cv.getContentJson());
            generationService.renderAndStore(jobId, doc);
            String html = renderService.renderHtml(doc);
            return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
        } catch (Exception e) {
            log.warn("Failed to render generated CV HTML for {}: {}", jobId, e.getMessage());
            return ResponseEntity.internalServerError().body("Failed to render CV: " + e.getMessage());
        }
    }

    @GetMapping("/cv-generate/pdf")
    public ResponseEntity<byte[]> downloadPdf(@RequestParam String jobId) {
        GeneratedCv cv = generatedCvManager.findByJobId(jobId).orElse(null);
        if (cv == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(("No generated CV for " + jobId).getBytes(StandardCharsets.UTF_8));
        }
        if ("ERROR".equals(cv.getStatus())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(("PDF unavailable — CV generation failed for this vacancy").getBytes(StandardCharsets.UTF_8));
        }
        try {
            byte[] pdf = cv.getPdfBytes();
            if (pdf == null || pdf.length == 0) {
                // Row predates HTML/PDF persistence — render once and backfill the stored pair.
                CvDocument doc = generationService.parse(cv.getContentJson());
                generationService.renderAndStore(jobId, doc);
                pdf = renderService.renderPdf(doc);
            }
            String candidateName = generationService.parse(cv.getContentJson()).name();
            String vacancyTitle = jobPostingManager.findByJobId(jobId).map(JobPosting::getTitle).orElse("");
            String filename = sanitizeFilename(
                    (candidateName == null || candidateName.isBlank() ? "CV" : candidateName)
                            + " - CV"
                            + (vacancyTitle == null || vacancyTitle.isBlank() ? "" : " (" + vacancyTitle + ")")
                            + ".pdf");
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentDisposition(ContentDisposition.attachment()
                    .filename(filename, StandardCharsets.UTF_8).build());
            return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
        } catch (Exception e) {
            log.warn("Failed to render generated CV PDF for {}: {}", jobId, e.getMessage());
            return ResponseEntity.internalServerError()
                    .body(("Failed to render CV PDF: " + e.getMessage()).getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Strips characters invalid in a filename on Windows/most filesystems (vacancy titles can contain slashes, colons, etc). */
    private String sanitizeFilename(String s) {
        return s.replaceAll("[\\\\/:*?\"<>|]", " ").replaceAll("\\s+", " ").trim();
    }

    private Map<String, Object> meta(GeneratedCv cv) {
        Map<String, Object> map = new HashMap<>();
        map.put("jobId", cv.getJobId());
        map.put("language", cv.getLanguage());
        map.put("provider", cv.getProvider());
        map.put("status", cv.getStatus() == null ? "OK" : cv.getStatus());
        map.put("contentJson", cv.getContentJson());
        map.put("createdAt", cv.getCreatedAt() == null ? null : cv.getCreatedAt().toString());
        map.put("updatedAt", cv.getUpdatedAt() == null ? null : cv.getUpdatedAt().toString());
        return map;
    }
}
