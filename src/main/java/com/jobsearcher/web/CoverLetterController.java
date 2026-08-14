package com.jobsearcher.web;

import com.jobsearcher.manager.GeneratedCoverLetterManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.GeneratedCoverLetter;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.CoverLetterDocument;
import com.jobsearcher.service.CoverLetterGenerationService;
import com.jobsearcher.service.CoverLetterRenderService;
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
 * Vacancy-tailored cover letter generation (see {@link CoverLetterGenerationService}) — structural
 * mirror of {@link CvGenerateController} under the {@code /api/cover-letter*} / {@code /cover-letter/html}
 * / {@code /cover-letter/pdf} namespace. {@code POST /api/cover-letter} validates and enqueues
 * (202 + id), the client polls {@code GET /api/cover-letter/poll/{id}}, then loads/edits the stored
 * result via the jobId-keyed endpoints. HTML and PDF are persisted on the row right after generation
 * (and after a JSON edit); the view/download endpoints serve the stored artifacts, falling back to
 * an on-demand render (with a backfill store) for rows lacking a persisted pair.
 */
@Controller
public class CoverLetterController {

    private static final Logger log = LoggerFactory.getLogger(CoverLetterController.class);

    private final CoverLetterGenerationService generationService;
    private final CoverLetterRenderService renderService;
    private final GeneratedCoverLetterManager coverLetterManager;
    private final JobPostingManager jobPostingManager;
    private final RateLimiterService rateLimiterService;

    public CoverLetterController(CoverLetterGenerationService generationService,
                                 CoverLetterRenderService renderService,
                                 GeneratedCoverLetterManager coverLetterManager,
                                 JobPostingManager jobPostingManager,
                                 RateLimiterService rateLimiterService) {
        this.generationService = generationService;
        this.renderService = renderService;
        this.coverLetterManager = coverLetterManager;
        this.jobPostingManager = jobPostingManager;
        this.rateLimiterService = rateLimiterService;
    }

    @PostMapping("/api/cover-letter")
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
     * Manual analogue of {@link #generate}: generates a tailored cover letter from a pasted vacancy
     * description instead of a stored {@link JobPosting}. Not tied to any jobId — polled the same
     * way via {@link #poll}, but the {@code DONE} result carries {@code contentJson}/{@code html}
     * directly (see {@link CoverLetterGenerationService#enqueueManual}).
     */
    @PostMapping("/api/cover-letter/manual")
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

    /**
     * Looks up a cached result for this exact (description, language) pair (see
     * {@link CoverLetterGenerationService#findCachedManual}) — the preview modal calls this to
     * restore a previously generated cover letter for the current pasted text instead of requiring
     * a fresh "Generate cover letter" click. 404 means no cached result; generate normally.
     */
    @PostMapping("/api/cover-letter/manual/cached")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> cachedManual(@RequestBody Map<String, String> body) {
        String description = body.get("description");
        String language = body.getOrDefault("language", "English");
        if (description == null || description.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "description is required"));
        }
        return generationService.findCachedManual(description, language)
                .map(cached -> ResponseEntity.ok(Map.<String, Object>of(
                        "contentJson", cached.getContentJson(), "html", cached.getHtmlText())))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** Deletes the cached result for this (description, language) pair — the pasted-text "Clear" button's DB counterpart. */
    @DeleteMapping("/api/cover-letter/manual/cached")
    @ResponseBody
    public ResponseEntity<Void> clearCachedManual(@RequestBody Map<String, String> body) {
        String description = body.get("description");
        String language = body.getOrDefault("language", "English");
        if (description != null && !description.isBlank()) {
            generationService.clearCachedManual(description, language);
        }
        return ResponseEntity.noContent().build();
    }

    /** Stateless PDF render for a manually-generated cover letter — takes the JSON straight from the poll result, nothing stored server-side. */
    @PostMapping("/api/cover-letter/manual/pdf")
    public ResponseEntity<byte[]> downloadManualPdf(@RequestBody Map<String, String> body) {
        String contentJson = body.get("contentJson");
        if (contentJson == null || contentJson.isBlank()) {
            return ResponseEntity.badRequest().body("contentJson is required".getBytes(StandardCharsets.UTF_8));
        }
        try {
            CoverLetterDocument doc = generationService.parse(contentJson);
            byte[] pdf = renderService.renderPdf(doc);
            String filename = buildFilename(doc.name(), doc.vacancyTitle());
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentDisposition(ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build());
            return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
        } catch (Exception e) {
            log.warn("Failed to render manual generated cover letter PDF: {}", e.getMessage());
            return ResponseEntity.internalServerError()
                    .body(("Failed to render cover letter PDF: " + e.getMessage()).getBytes(StandardCharsets.UTF_8));
        }
    }

    @GetMapping("/api/cover-letter/poll/{id}")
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

    /**
     * 200 with the stored row if one exists; otherwise 202 {@code {status: "PENDING"}} if a generation
     * is still queued/running for this jobId (checked via {@link RateLimiterService#isJobQueued}, backed
     * by the durable {@code llm_processing_queue} table so it survives a page reload — see
     * {@link CvGenerateController#get}, same fix applied here); else 404.
     */
    @GetMapping("/api/cover-letter")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> get(@RequestParam String jobId) {
        return coverLetterManager.findByJobId(jobId)
                .map(cl -> ResponseEntity.ok(meta(cl)))
                .orElseGet(() -> rateLimiterService.isJobQueued(jobId, RateLimiterService.RequestType.COVER_LETTER_GENERATE)
                        ? ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("status", "PENDING"))
                        : ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No generated cover letter for " + jobId)));
    }

    @PutMapping("/api/cover-letter")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> update(@RequestParam String jobId, @RequestBody Map<String, String> body) {
        String contentJson = body.get("contentJson");
        if (contentJson == null || contentJson.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "contentJson is required"));
        }
        CoverLetterDocument doc;
        try {
            doc = generationService.parse(contentJson);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid cover letter JSON: " + e.getMessage()));
        }
        return coverLetterManager.updateContent(jobId, contentJson)
                .map(cl -> {
                    generationService.renderAndStore(jobId, doc);
                    return ResponseEntity.ok(meta(cl));
                })
                .orElse(ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No generated cover letter for " + jobId)));
    }

    @DeleteMapping("/api/cover-letter")
    @ResponseBody
    public ResponseEntity<Void> delete(@RequestParam String jobId) {
        coverLetterManager.deleteByJobId(jobId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/cover-letter/html")
    public ResponseEntity<String> viewHtml(@RequestParam String jobId) {
        GeneratedCoverLetter cl = coverLetterManager.findByJobId(jobId).orElse(null);
        if (cl == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("No generated cover letter for " + jobId);
        }
        if (cl.getHtmlText() != null && !cl.getHtmlText().isBlank()) {
            return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(cl.getHtmlText());
        }
        try {
            // Row lacks a persisted render — render once and backfill the stored pair.
            CoverLetterDocument doc = generationService.parse(cl.getContentJson());
            generationService.renderAndStore(jobId, doc);
            String html = renderService.renderHtml(doc);
            return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
        } catch (Exception e) {
            log.warn("Failed to render generated cover letter HTML for {}: {}", jobId, e.getMessage());
            return ResponseEntity.internalServerError().body("Failed to render cover letter: " + e.getMessage());
        }
    }

    @GetMapping("/cover-letter/pdf")
    public ResponseEntity<byte[]> downloadPdf(@RequestParam String jobId) {
        GeneratedCoverLetter cl = coverLetterManager.findByJobId(jobId).orElse(null);
        if (cl == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(("No generated cover letter for " + jobId).getBytes(StandardCharsets.UTF_8));
        }
        if ("ERROR".equals(cl.getStatus())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(("PDF unavailable — cover letter generation failed for this vacancy").getBytes(StandardCharsets.UTF_8));
        }
        try {
            byte[] pdf = cl.getPdfBytes();
            if (pdf == null || pdf.length == 0) {
                // Row lacks a persisted render — render once and backfill the stored pair.
                CoverLetterDocument doc = generationService.parse(cl.getContentJson());
                generationService.renderAndStore(jobId, doc);
                pdf = renderService.renderPdf(doc);
            }
            String candidateName = generationService.parse(cl.getContentJson()).name();
            String vacancyTitle = jobPostingManager.findByJobId(jobId).map(JobPosting::getTitle).orElse("");
            String filename = buildFilename(candidateName, vacancyTitle);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentDisposition(ContentDisposition.attachment()
                    .filename(filename, StandardCharsets.UTF_8).build());
            return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
        } catch (Exception e) {
            log.warn("Failed to render generated cover letter PDF for {}: {}", jobId, e.getMessage());
            return ResponseEntity.internalServerError()
                    .body(("Failed to render cover letter PDF: " + e.getMessage()).getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Filename {@code <candidate name> - Cover Letter (<vacancy title>).pdf}, sanitized like the CV download. */
    private String buildFilename(String candidateName, String vacancyTitle) {
        return sanitizeFilename(
                (candidateName == null || candidateName.isBlank() ? "Cover Letter" : candidateName)
                        + " - Cover Letter"
                        + (vacancyTitle == null || vacancyTitle.isBlank() ? "" : " (" + vacancyTitle + ")")
                        + ".pdf");
    }

    /** Strips characters invalid in a filename on Windows/most filesystems (vacancy titles can contain slashes, colons, etc). */
    private String sanitizeFilename(String s) {
        return s.replaceAll("[\\\\/:*?\"<>|]", " ").replaceAll("\\s+", " ").trim();
    }

    private Map<String, Object> meta(GeneratedCoverLetter cl) {
        Map<String, Object> map = new HashMap<>();
        map.put("jobId", cl.getJobId());
        map.put("language", cl.getLanguage());
        map.put("provider", cl.getProvider());
        map.put("status", cl.getStatus() == null ? "OK" : cl.getStatus());
        map.put("atsWarning", cl.getAtsWarning());
        map.put("contentJson", cl.getContentJson());
        map.put("createdAt", cl.getCreatedAt() == null ? null : cl.getCreatedAt().toString());
        map.put("updatedAt", cl.getUpdatedAt() == null ? null : cl.getUpdatedAt().toString());
        return map;
    }
}
