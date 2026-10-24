package com.jobsearcher.web;

import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.KnowledgeBankEntry;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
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
    private final KnowledgeBankManager knowledgeBankManager;
    private final JobPostingManager jobPostingManager;
    private final RateLimiterService rateLimiterService;

    public CvGenerateController(CvGenerationService generationService,
                                CvRenderService renderService,
                                GeneratedCvManager generatedCvManager,
                                KnowledgeBankManager knowledgeBankManager,
                                JobPostingManager jobPostingManager,
                                RateLimiterService rateLimiterService) {
        this.generationService = generationService;
        this.renderService = renderService;
        this.generatedCvManager = generatedCvManager;
        this.knowledgeBankManager = knowledgeBankManager;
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

    /**
     * Looks up a cached result for this exact (description, language) pair (see
     * {@link CvGenerationService#findCachedManual}) — the modal calls this before enqueueing so
     * re-opening it with unchanged pasted text returns the previously generated CV instantly instead
     * of waiting on the LLM rate-limit queue again. 404 means no cached result; generate normally.
     */
    @PostMapping("/api/cv-generate/manual/cached")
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
    @DeleteMapping("/api/cv-generate/manual/cached")
    @ResponseBody
    public ResponseEntity<Void> clearCachedManual(@RequestBody Map<String, String> body) {
        String description = body.get("description");
        String language = body.getOrDefault("language", "English");
        if (description != null && !description.isBlank()) {
            generationService.clearCachedManual(description, language);
        }
        return ResponseEntity.noContent().build();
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

    /**
     * Attaches an existing Tailored CV from another vacancy ({@code sourceJobId}) onto {@code
     * targetJobId} — no LLM call, see {@link CvGenerationService#attachCv}. 404 if either vacancy or the
     * source CV doesn't exist. Alternatively {@code pdfBase64} (+ {@code filename}, optional {@code name})
     * attaches a ready PDF as-is via {@link CvGenerationService#attachPdf}; 400 if it is not a usable PDF.
     */
    @PostMapping("/api/cv-generate/attach")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> attach(@RequestBody Map<String, String> body) {
        String targetJobId = body.get("targetJobId");
        String sourceJobId = body.get("sourceJobId");
        String pdfBase64 = body.get("pdfBase64");
        boolean directPdf = pdfBase64 != null && !pdfBase64.isBlank();
        if (targetJobId == null || targetJobId.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "targetJobId is required"));
        }
        if (!directPdf && (sourceJobId == null || sourceJobId.isBlank())) {
            return ResponseEntity.badRequest().body(Map.of("error", "sourceJobId or pdfBase64 is required"));
        }
        if (jobPostingManager.findByJobId(targetJobId).isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Vacancy not found: " + targetJobId));
        }
        try {
            GeneratedCv cv = directPdf
                    ? generationService.attachPdf(targetJobId, Base64.getDecoder().decode(pdfBase64.trim()),
                            body.get("filename"), body.get("name"), body.get("language"))
                    : generationService.attachCv(targetJobId, sourceJobId, null, body.get("language"));
            return ResponseEntity.ok(meta(cv));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            log.warn("Failed to attach CV from {} to {}: {}", sourceJobId, targetJobId, e.getMessage());
            return ResponseEntity.badRequest().body(Map.of("error", "Failed to attach CV: " + e.getMessage()));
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
                    } else if ("NEEDS_INPUT".equals(r.status())) {
                        // The LLM asked the candidate to clarify — surface jobId (null on the manual path)
                        // and the questions JSON so the frontend can collect answers.
                        body.put("jobId", r.result().get("jobId"));
                        body.put("clarifications", r.result().get("clarifications"));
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
     * by the durable {@code llm_processing_queue} table so it survives a page/extension reload — see
     * the side panel's {@code refreshCvStatus}, which used to lose the "Generating…" indicator on reload
     * because a 404 here was indistinguishable from "never started"); else 404.
     */
    @GetMapping("/api/cv-generate")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> get(@RequestParam String jobId) {
        return generatedCvManager.findByJobId(jobId)
                .map(cv -> ResponseEntity.ok(meta(cv)))
                .orElseGet(() -> rateLimiterService.isJobQueued(jobId, RateLimiterService.RequestType.CV_GENERATE)
                        ? ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("status", "PENDING"))
                        : ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No generated CV for " + jobId)));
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
            generationService.validateCompleteDocument(doc);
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

    /**
     * Submits candidate answers to a vacancy's pending clarification questions and re-triggers a fresh
     * generation (see {@link CvGenerationService#answerClarifications}). Body:
     * {@code {jobId, language?, answers: [{project, skill, answer}, ...]}}. Validates the vacancy has a
     * pending {@code NEEDS_INPUT} row (404 if no row, 409 if it isn't awaiting input) and at least one
     * non-blank answer, then returns {@code 202 {id}} — the same shape as {@code POST /api/cv-generate},
     * so the chat widget keeps polling the same {@code /api/cv-generate/poll/{id}} endpoint in place.
     */
    @PostMapping("/api/cv-generate/answer-clarifications")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> answerClarifications(@RequestBody Map<String, Object> body) {
        Object jobIdObj = body.get("jobId");
        String jobId = jobIdObj == null ? null : jobIdObj.toString();
        if (jobId == null || jobId.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "jobId is required"));
        }
        GeneratedCv cv = generatedCvManager.findByJobId(jobId).orElse(null);
        if (cv == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No generated CV for " + jobId));
        }
        if (!"NEEDS_INPUT".equals(cv.getStatus())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "No pending clarifications for " + jobId));
        }
        Object answersObj = body.get("answers");
        if (!(answersObj instanceof List<?> rawAnswers) || rawAnswers.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "answers array is required"));
        }
        List<CvGenerationService.AnswerEntry> answers = new ArrayList<>();
        for (Object o : rawAnswers) {
            if (!(o instanceof Map<?, ?> m)) continue;
            Object project = m.get("project");
            Object skill = m.get("skill");
            Object answer = m.get("answer");
            if (answer == null) continue;
            answers.add(new CvGenerationService.AnswerEntry(
                    project == null ? "" : project.toString(),
                    skill == null ? "" : skill.toString(),
                    answer.toString()));
        }
        boolean hasAnswer = answers.stream().anyMatch(a -> a.answer() != null && !a.answer().isBlank());
        if (!hasAnswer) {
            return ResponseEntity.badRequest().body(Map.of("error", "At least one non-blank answer is required"));
        }
        Object languageObj = body.get("language");
        String language = languageObj == null ? cv.getLanguage() : languageObj.toString();
        String id = generationService.answerClarifications(jobId, language, answers);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    /**
     * The resolved knowledge-bank dialogue history for one vacancy, oldest first — what the chat
     * widget shows as prior rounds alongside the currently-pending questions
     * ({@code GET /api/cv-generate?jobId=}'s {@code pendingClarifications}). Always 200 with a
     * (possibly empty) {@code history} array.
     */
    @GetMapping("/api/cv-generate/clarification-history")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> clarificationHistory(@RequestParam String jobId) {
        List<Map<String, Object>> history = knowledgeBankManager.findByJobId(jobId).stream()
                .map(this::knowledgeBankEntryMeta)
                .toList();
        Map<String, Object> body = new HashMap<>();
        body.put("jobId", jobId);
        body.put("history", history);
        return ResponseEntity.ok(body);
    }

    private Map<String, Object> knowledgeBankEntryMeta(KnowledgeBankEntry e) {
        Map<String, Object> m = new HashMap<>();
        m.put("project", e.getProject());
        m.put("skill", e.getSkill());
        m.put("question", e.getQuestion());
        m.put("answer", e.getDescription());
        m.put("resolvedAt", e.getUpdatedAt() == null ? null : e.getUpdatedAt().toString());
        return m;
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
        if (generationService.isDirectAttach(cv)) {
            // Metadata-only content_json — re-rendering would overwrite the attached PDF with a blank template.
            String html = generationService.directAttachViewerHtml(cv);
            generatedCvManager.updateHtml(jobId, html);
            return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
        }
        try {
            CvDocument doc = generationService.parse(cv.getContentJson());
            if (hasPdf(cv)) {
                // A stored PDF is authoritative — a read only backfills the missing HTML, never the PDF.
                String html = renderService.renderHtml(doc);
                generatedCvManager.updateHtml(jobId, html);
                return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
            }
            // Row predates HTML/PDF persistence — render once and backfill the stored pair.
            generationService.renderAndStore(jobId, doc);
            String html = renderService.renderHtml(doc);
            return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
        } catch (Exception e) {
            log.warn("Failed to render generated CV HTML for {}: {}", jobId, e.getMessage());
            return ResponseEntity.internalServerError().body("Failed to render CV: " + e.getMessage());
        }
    }

    private static boolean hasPdf(GeneratedCv cv) {
        return cv.getPdfBytes() != null && cv.getPdfBytes().length > 0;
    }

    @GetMapping("/cv-generate/pdf")
    public ResponseEntity<byte[]> downloadPdf(@RequestParam(required = false) String jobId) {
        GeneratedCv cv = (jobId != null && !jobId.isBlank())
                ? generatedCvManager.findByJobId(jobId).orElse(null)
                : null;
        if (cv == null || "ERROR".equals(cv.getStatus())) {
            cv = generatedCvManager.findLatestWorking().orElse(null);
        }
        if (cv == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(("No generated CV available").getBytes(StandardCharsets.UTF_8));
        }
        try {
            byte[] pdf = cv.getPdfBytes();
            if (!hasPdf(cv) && generationService.isDirectAttach(cv)) {
                // The attached PDF bytes are the only source of truth — never synthesize a replacement.
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(("Attached CV PDF is missing for " + cv.getJobId()).getBytes(StandardCharsets.UTF_8));
            }
            if (!hasPdf(cv)) {
                // Row predates HTML/PDF persistence — render once and backfill the stored pair.
                CvDocument doc = generationService.parse(cv.getContentJson());
                generationService.renderAndStore(cv.getJobId(), doc);
                pdf = renderService.renderPdf(doc);
            }
            String candidateName = generationService.parse(cv.getContentJson()).name();
            String vacancyTitle = (jobId != null && !jobId.isBlank())
                    ? jobPostingManager.findByJobId(jobId).map(JobPosting::getTitle).orElse("")
                    : "";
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
        map.put("atsWarning", cv.getAtsWarning());
        map.put("pendingClarifications", cv.getPendingClarifications());
        map.put("contentJson", cv.getContentJson());
        map.put("createdAt", cv.getCreatedAt() == null ? null : cv.getCreatedAt().toString());
        map.put("updatedAt", cv.getUpdatedAt() == null ? null : cv.getUpdatedAt().toString());
        return map;
    }
}
