package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.GeneratedCoverLetterManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.ManualCoverLetterGenerationManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.ManualCoverLetterGeneration;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates a vacancy-tailored cover letter from the master CV stored on `/profile`
 * (`js_properties` key {@code candidate_profile_text}) and the vacancy's description, via whichever
 * {@link com.jobsearcher.service.llm.LLMAbstractEngine} is active ({@link RateLimiterService#getEngine()}).
 * Structural mirror of {@link CvGenerationService} — same durable queue, prompt-injection defence and
 * render-then-store lifecycle — but produces a flat {@link CoverLetterDocument} rather than a
 * structured {@link CvDocument}, and deliberately omits the optional drafter/reviewer second pass
 * (that stayed scoped to CV generation).
 *
 * <p>Requests ride {@link RateLimiterService#enqueuePersisted} with
 * {@link RateLimiterService.RequestType#COVER_LETTER_GENERATE} (payload: jobId + language) — durable
 * across restarts, FIFO, rate-limited, pollable by id. The handler (registered here in the
 * constructor) builds the prompt, calls the engine, parses the response as {@link CoverLetterDocument}
 * JSON, upserts a {@link com.jobsearcher.model.GeneratedCoverLetter} row, then immediately renders
 * and stores the HTML/PDF pair via {@link #renderAndStore} (also re-run after a user JSON edit).
 */
@Service
public class CoverLetterGenerationService {

    private static final Logger log = LoggerFactory.getLogger(CoverLetterGenerationService.class);

    public static final String PROMPT_KEY = "cover_letter_generate_prompt";
    public static final String PROFILE_TEXT_KEY = "candidate_profile_text";

    /** Per-request-type model override for cover-letter generation — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. */
    public static final String MODEL_OVERRIDE_KEY = "cover_letter_generate_model_override";

    /** Same fence-stripping as {@code CvGenerationService} — models sometimes wrap JSON in ``` despite instructions. */
    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final RateLimiterService rateLimiterService;
    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final ModelOverrideManager modelOverrideManager;
    private final GeneratedCoverLetterManager coverLetterManager;
    private final ManualCoverLetterGenerationManager manualCoverLetterGenerationManager;
    private final CoverLetterRenderService renderService;
    private final DefaultValuesConfig defaultValuesConfig;
    private final VacancyDescriptionRefresher descriptionRefresher;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public CoverLetterGenerationService(RateLimiterService rateLimiterService,
                                        JobPostingManager jobPostingManager,
                                        JsPropertyManager jsPropertyManager,
                                        ModelOverrideManager modelOverrideManager,
                                        GeneratedCoverLetterManager coverLetterManager,
                                        ManualCoverLetterGenerationManager manualCoverLetterGenerationManager,
                                        CoverLetterRenderService renderService,
                                        DefaultValuesConfig defaultValuesConfig,
                                        VacancyDescriptionRefresher descriptionRefresher) {
        this.rateLimiterService = rateLimiterService;
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.modelOverrideManager = modelOverrideManager;
        this.coverLetterManager = coverLetterManager;
        this.manualCoverLetterGenerationManager = manualCoverLetterGenerationManager;
        this.renderService = renderService;
        this.defaultValuesConfig = defaultValuesConfig;
        this.descriptionRefresher = descriptionRefresher;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.COVER_LETTER_GENERATE, this::runGenerate);
    }

    /** The master CV text from `/profile`; blank means generation cannot run. */
    public String getMasterCv() {
        return jsPropertyManager.findById(PROFILE_TEXT_KEY).map(JsProperty::getValue).orElse("");
    }

    /**
     * Resolves the {@link #MODEL_OVERRIDE_KEY} provider+model override once, at enqueue time, and
     * embeds it into {@code payload} so the handler targets that engine/model even if the setting is
     * changed before the request runs (see {@link RateLimiterService#splitModelOverride}).
     */
    private void putOverride(Map<String, String> payload) {
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
    }

    /** Enqueues generation (durable, fire-and-forget) and returns the id to poll via {@link RateLimiterService#pollResult}. */
    public String enqueue(String jobId, String language) {
        log.info("Cover letter generate queued: jobId={}, language={}", jobId, language);
        Map<String, String> payload = new HashMap<>();
        payload.put("jobId", jobId);
        payload.put("language", language);
        payload.put("source", "webapp:CoverLetterGenerationService#enqueue (per-vacancy Generate cover letter button)");
        putOverride(payload);
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.COVER_LETTER_GENERATE, payload);
    }

    /**
     * Enqueues generation from a manually-pasted vacancy description instead of a stored
     * {@link JobPosting} — the manual analogue on `/vacancies`. Not tied to any jobId: the poll
     * result carries the generated {@code contentJson}/{@code html} directly (see
     * {@link #doGenerateManual}) and nothing is persisted to the {@code generated_cover_letters} table.
     */
    public String enqueueManual(String description, String language) {
        log.info("Cover letter generate (manual) queued: language={}, descriptionLength={}",
                language, description == null ? 0 : description.length());
        Map<String, String> payload = new HashMap<>();
        payload.put("description", description);
        payload.put("language", language);
        payload.put("source", "webapp:CoverLetterGenerationService#enqueueManual (manual pasted-vacancy cover letter modal)");
        putOverride(payload);
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.COVER_LETTER_GENERATE, payload);
    }

    /**
     * Parses {@code contentJson} as a {@link CoverLetterDocument}, throwing if it doesn't match the
     * schema. Tolerates {@code body} returned as a bare string instead of an array of paragraphs.
     */
    public CoverLetterDocument parse(String contentJson) throws Exception {
        JsonNode root = objectMapper.readTree(contentJson);
        normalizeBody(root);
        return objectMapper.treeToValue(root, CoverLetterDocument.class);
    }

    /** {@code body} must be {@code [string]}; tolerates a single bare string (split into paragraphs on blank lines). */
    private void normalizeBody(JsonNode root) {
        if (!(root instanceof ObjectNode obj)) return;
        JsonNode body = obj.get("body");
        if (body == null || body.isNull() || body.isArray()) return;
        if (body.isTextual()) {
            ArrayNode result = objectMapper.createArrayNode();
            for (String para : body.asText().split("\\n\\s*\\n")) {
                if (!para.isBlank()) result.add(para.trim());
            }
            if (result.isEmpty()) result.add(body.asText());
            obj.set("body", result);
        }
    }

    private Map<String, Object> runGenerate(Map<String, String> payload) throws Exception {
        String language = payload.getOrDefault("language", "English");
        String jobId = payload.get("jobId");
        // Provider+model override fixed into the payload at enqueue time; use it if present, else the
        // globally-active engine's normal heaviest-first cascade.
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String model = payload.getOrDefault("llmModel", "");
        if (jobId == null) {
            return doGenerateManual(payload.get("description"), language, engine, model);
        }
        try {
            return doGenerate(jobId, language, engine, model);
        } catch (Exception e) {
            coverLetterManager.markErrorIfAbsent(jobId, language, engine.getProviderId().name(),
                    buildErrorHtml(e.getMessage()));
            throw e;
        }
    }

    private Map<String, Object> doGenerate(String jobId, String language, LLMAbstractEngine engine, String model) throws Exception {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new IllegalStateException("Vacancy not found: " + jobId));
        job = descriptionRefresher.ensureDescription(job);
        String description = job.getDescription();
        if (description == null || description.isBlank()) {
            throw new IllegalStateException("Vacancy has no description — refresh it first");
        }
        String masterCv = getMasterCv();
        if (masterCv.isBlank()) {
            throw new IllegalStateException("Master CV on /profile is empty — import or paste it first");
        }

        String fullPrompt = buildPrompt(language, masterCv, nullSafe(job.getTitle()), nullSafe(job.getCompany()), description);
        log.info("Cover letter generate: LLM request for jobId={} ({} chars):\n{}", jobId, fullPrompt.length(), fullPrompt);
        String response = engine.submitFrom(fullPrompt, model);
        log.info("Cover letter generate: LLM response for jobId={} ({} chars):\n{}", jobId, response.length(), response);
        CoverLetterDocument doc = parseOrThrow(stripCodeFence(response), jobId);
        // Re-serialize the parsed document (not the raw text) so the stored JSON is guaranteed clean.
        String normalized = objectMapper.writeValueAsString(doc);
        String provider = engine.getProviderId().name();
        coverLetterManager.upsert(jobId, language, normalized, provider);
        renderAndStore(jobId, doc);
        log.info("Cover letter generated for {} ({} chars JSON, provider={})", jobId, normalized.length(), provider);
        return Map.of("jobId", jobId);
    }

    /**
     * Manual analogue of {@link #doGenerate}: builds the same prompt from a pasted description
     * instead of a stored {@link JobPosting}, and returns the generated JSON + rendered HTML
     * straight in the result map (no {@code generated_cover_letters} row, no jobId). PDF is rendered
     * separately, on demand, from the returned JSON.
     */
    private Map<String, Object> doGenerateManual(String description, String language, LLMAbstractEngine engine, String model) throws Exception {
        if (description == null || description.isBlank()) {
            throw new IllegalStateException("Vacancy description text is required");
        }
        String masterCv = getMasterCv();
        if (masterCv.isBlank()) {
            throw new IllegalStateException("Master CV on /profile is empty — import or paste it first");
        }

        String fullPrompt = buildPrompt(language, masterCv, null, null, description);
        log.info("Cover letter generate (manual): LLM request ({} chars):\n{}", fullPrompt.length(), fullPrompt);
        String response = engine.submitFrom(fullPrompt, model);
        log.info("Cover letter generate (manual): LLM response ({} chars):\n{}", response.length(), response);
        CoverLetterDocument doc = parseOrThrow(stripCodeFence(response), "manual");
        String normalized = objectMapper.writeValueAsString(doc);
        String html = renderService.renderHtml(doc);
        log.info("Cover letter generated (manual): {} chars JSON, provider={}", normalized.length(), engine.getProviderId());
        manualCoverLetterGenerationManager.save(description, language, normalized, html);
        return Map.of("contentJson", normalized, "html", html);
    }

    /**
     * A previously generated result for this exact (description, language) pair, if any — lets the
     * "Generate CV from pasted vacancy text" preview modal restore a cover letter it already
     * generated for the current pasted text instead of requiring a fresh "Generate cover letter"
     * click (and LLM call) every time the modal reopens. See {@link ManualCoverLetterGenerationManager}.
     */
    public Optional<ManualCoverLetterGeneration> findCachedManual(String description, String language) {
        return manualCoverLetterGenerationManager.findCached(description, language);
    }

    /** Deletes the cached result for this (description, language) pair — the pasted-text "Clear" button's DB counterpart. */
    public void clearCachedManual(String description, String language) {
        manualCoverLetterGenerationManager.clear(description, language);
    }

    /**
     * Assembles the final prompt: the active {@link #PROMPT_KEY} template (falling back to
     * {@link DefaultValuesConfig#getCoverLetterGeneratePrompt()} when unset/blank), the language
     * instruction, the master CV, and the vacancy — whose scraped, externally-controlled
     * {@code description} is wrapped via {@link PromptSafety#wrapUntrusted}/{@link PromptSafety#INJECTION_GUARD}
     * exactly like {@link CvGenerationService}, so injection defence always holds regardless of the
     * user-edited template. {@code title}/{@code company} are null for the manual path.
     */
    private String buildPrompt(String language, String masterCv, String title, String company, String description) {
        String prompt = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getCoverLetterGeneratePrompt());
        StringBuilder vacancy = new StringBuilder("\n\nVACANCY:");
        if (title != null) vacancy.append("\nTitle: ").append(title);
        if (company != null) vacancy.append("\nCompany: ").append(company);
        vacancy.append("\nDescription:\n").append(PromptSafety.wrapUntrusted(description));
        return prompt
                + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\nWrite all cover letter content in " + language + "."
                + "\n\nMASTER CV:\n" + masterCv
                + vacancy;
    }

    private CoverLetterDocument parseOrThrow(String json, String logLabel) throws Exception {
        try {
            return parse(json);
        } catch (Exception e) {
            log.warn("Cover letter generate: response for {} is not valid CoverLetterDocument JSON: {}", logLabel, e.getMessage());
            throw new IllegalStateException("LLM returned unparseable cover letter JSON: " + e.getMessage());
        }
    }

    /**
     * Renders {@code doc} to HTML and PDF, runs the passive readability check on the PDF
     * ({@link CoverLetterRenderService#verifyReadability}), and persists all three onto the
     * {@code generated_cover_letters} row. A render failure is logged but never fails the caller —
     * the JSON is already stored, and the view/download endpoints fall back to rendering on demand.
     * {@code renderAndStore} is also re-run by {@code CoverLetterController} after a JSON edit.
     */
    public void renderAndStore(String jobId, CoverLetterDocument doc) {
        try {
            String html = renderService.renderHtml(doc);
            byte[] pdf = renderService.renderPdf(doc);
            String warning = renderService.verifyReadability(doc, pdf);
            if (warning != null) {
                log.warn("Readability check flagged generated cover letter for {}: {}", jobId, warning);
            }
            coverLetterManager.updateRendered(jobId, html, pdf, warning);
        } catch (Exception e) {
            log.warn("Failed to render/store cover letter HTML+PDF for {}: {}", jobId, e.getMessage());
        }
    }

    private String stripCodeFence(String text) {
        Matcher m = CODE_FENCE.matcher(text);
        return m.find() ? m.group(1) : text.trim();
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }

    /** Stand-in HTML for a failed generation — stored on the {@code generated_cover_letters} row (status ERROR) and served in place of a real letter; no PDF is ever produced for it. */
    private String buildErrorHtml(String errorMessage) {
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>Cover letter generation failed</title>"
                + "<style>body{font-family:sans-serif;padding:2rem;color:#212529;background:#fff}"
                + ".err-box{border:1px solid #dc3545;background:#f8d7da;border-radius:6px;padding:1.5rem;max-width:640px}"
                + "h2{color:#842029;margin-top:0}code{white-space:pre-wrap;word-break:break-word;display:block;margin-top:.5rem}</style>"
                + "</head><body><div class=\"err-box\"><h2>Cover letter generation failed</h2>"
                + "<p>The LLM did not return a usable cover letter for this vacancy — no PDF is available.</p>"
                + "<p><strong>Error:</strong><code>" + escapeHtml(nullSafe(errorMessage)) + "</code></p>"
                + "</div></body></html>";
    }

    private String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
