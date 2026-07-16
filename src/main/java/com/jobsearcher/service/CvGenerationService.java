package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates a vacancy-tailored CV from the master CV stored on `/profile`
 * (`js_properties` key {@code candidate_profile_text}) and the vacancy's description, via whichever
 * {@link com.jobsearcher.service.llm.LLMAbstractEngine} is active ({@link RateLimiterService#getEngine()}).
 *
 * <p>Requests ride {@link RateLimiterService#enqueuePersisted} with
 * {@link RateLimiterService.RequestType#CV_GENERATE} (payload: jobId + language), same as
 * translate/verify-key — durable across restarts, FIFO, rate-limited, pollable by id. The handler
 * (registered here in the constructor) builds the prompt, calls the engine, parses the response as
 * {@link CvDocument} JSON, upserts a {@link GeneratedCv} row, then immediately renders and stores
 * the HTML/PDF pair via {@link #renderAndStore} (also re-run after a user JSON edit) so download
 * endpoints serve the persisted artifacts without re-rendering.
 */
@Service
public class CvGenerationService {

    private static final Logger log = LoggerFactory.getLogger(CvGenerationService.class);

    public static final String PROMPT_KEY = "cv_generate_prompt";
    public static final String DEFAULT_PROMPT = """
        You are an expert CV writer. Using the candidate's MASTER CV and the target VACANCY below, \
        produce a version of the CV tailored to this vacancy.
        Strict rules:
        - Use ONLY facts present in the master CV. Never invent employers, dates, technologies, projects, certificates or achievements.
        - You may reorder items, rephrase wording, shorten irrelevant entries and expand relevant ones, but every claim must be traceable to the master CV.
        - Keep every job position from the master CV (do not drop employment history). Give relevant positions detailed bullets; compress irrelevant ones to 1-2 short bullets.
        - Tailor the professional title and the summary to the vacancy.
        - Order skill groups, and skills inside each group, by relevance to the vacancy.
        - Copy the candidate's name and contact line verbatim from the master CV.
        Respond ONLY with valid JSON (no code fences, no commentary) matching exactly this schema:
        {"name": string, "title": string, "contacts": string, "summary": string, \
        "skills": [{"category": string, "items": string}], \
        "experience": [{"period": string, "company": string, "role": string, "bullets": [string], "tools": string}], \
        "education": [string]}""";

    /** Same fence-stripping as {@code CvMatchService} — models sometimes wrap JSON in ``` despite instructions. */
    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    public static final String PROFILE_TEXT_KEY = "candidate_profile_text";

    private final RateLimiterService rateLimiterService;
    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final GeneratedCvManager generatedCvManager;
    private final CvRenderService renderService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public CvGenerationService(RateLimiterService rateLimiterService,
                               JobPostingManager jobPostingManager,
                               JsPropertyManager jsPropertyManager,
                               GeneratedCvManager generatedCvManager,
                               CvRenderService renderService) {
        this.rateLimiterService = rateLimiterService;
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.generatedCvManager = generatedCvManager;
        this.renderService = renderService;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.CV_GENERATE, this::runGenerate);
    }

    /** The master CV text from `/profile`; blank means generation cannot run. */
    public String getMasterCv() {
        return jsPropertyManager.findById(PROFILE_TEXT_KEY).map(JsProperty::getValue).orElse("");
    }

    /** Enqueues generation (durable, fire-and-forget) and returns the id to poll via {@link RateLimiterService#pollResult}. */
    public String enqueue(String jobId, String language) {
        log.info("CV generate queued: jobId={}, language={}", jobId, language);
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.CV_GENERATE,
                Map.of("jobId", jobId, "language", language));
    }

    /**
     * Enqueues generation from a manually-pasted vacancy description instead of a stored
     * {@link JobPosting} — the manual analogue on `/vacancies` for a vacancy the app hasn't
     * scraped (or whose description is missing). Not tied to any jobId: the poll result carries
     * the generated {@code contentJson}/{@code html} directly (see {@link #doGenerateManual})
     * rather than being looked up afterward via {@link GeneratedCvManager}, and nothing is
     * persisted to the {@code generated_cvs} table.
     */
    public String enqueueManual(String description, String language) {
        log.info("CV generate (manual) queued: language={}, descriptionLength={}",
                language, description == null ? 0 : description.length());
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.CV_GENERATE,
                Map.of("description", description, "language", language));
    }

    /**
     * Parses {@code contentJson} as a {@link CvDocument}, throwing if it doesn't match the schema.
     * First runs {@link #normalizeCvJson} over the raw tree — despite the schema spelled out in
     * {@link #DEFAULT_PROMPT}, models occasionally return {@code skills}/{@code education} in a
     * slightly different (but unambiguously recoverable) shape, e.g. a bare object instead of a
     * one-element array, or a map of category→items instead of {@code {category, items}} objects.
     */
    public CvDocument parse(String contentJson) throws Exception {
        JsonNode root = objectMapper.readTree(contentJson);
        normalizeCvJson(root);
        return objectMapper.treeToValue(root, CvDocument.class);
    }

    private void normalizeCvJson(JsonNode root) {
        if (!(root instanceof ObjectNode obj)) return;
        normalizeSkills(obj);
        normalizeEducation(obj);
        normalizeExperience(obj);
    }

    /** {@code skills} must be {@code [{category, items}]}; tolerates a bare {@code {category, items}} object or a {category: items} map. */
    private void normalizeSkills(ObjectNode obj) {
        JsonNode skills = obj.get("skills");
        if (skills == null || skills.isNull()) return;
        ArrayNode result = objectMapper.createArrayNode();
        if (skills.isArray()) {
            skills.forEach(el -> result.add(normalizeSkillGroup(el)));
        } else if (skills.isObject()) {
            if (skills.has("category") || skills.has("items")) {
                result.add(normalizeSkillGroup(skills));
            } else {
                skills.fields().forEachRemaining(e -> result.add(objectMapper.createObjectNode()
                        .put("category", e.getKey())
                        .put("items", stringifyItems(e.getValue()))));
            }
        } else {
            return;
        }
        obj.set("skills", result);
    }

    /** A single {category, items} group; {@code items} must be a comma-separated string, tolerates an array of skill strings. */
    private JsonNode normalizeSkillGroup(JsonNode el) {
        if (!(el instanceof ObjectNode on)) return el;
        JsonNode items = on.get("items");
        if (items != null && items.isArray()) {
            on.put("items", stringifyItems(items));
        }
        return on;
    }

    private String stringifyItems(JsonNode node) {
        if (node.isArray()) {
            List<String> parts = new ArrayList<>();
            node.forEach(n -> parts.add(n.isTextual() ? n.asText() : n.toString()));
            return String.join(", ", parts);
        }
        return node.asText();
    }

    /** {@code education} must be {@code [string]}; tolerates entries returned as objects (e.g. {institution, degree, year}) by flattening them to a single descriptive string. */
    private void normalizeEducation(ObjectNode obj) {
        JsonNode education = obj.get("education");
        if (education == null || education.isNull()) return;
        ArrayNode result = objectMapper.createArrayNode();
        if (education.isArray()) {
            education.forEach(el -> result.add(flattenToText(el)));
        } else {
            result.add(flattenToText(education));
        }
        obj.set("education", result);
    }

    private String flattenToText(JsonNode node) {
        if (node.isObject()) {
            List<String> parts = new ArrayList<>();
            node.fields().forEachRemaining(e -> {
                JsonNode v = e.getValue();
                if (v.isTextual() && !v.asText().isBlank()) parts.add(v.asText());
            });
            return String.join(", ", parts);
        }
        return node.asText();
    }

    /** {@code experience[].bullets} must be {@code [string]} (tolerates a bare string); {@code tools} must be a comma-separated string (tolerates an array). */
    private void normalizeExperience(ObjectNode obj) {
        JsonNode experience = obj.get("experience");
        if (experience == null || !experience.isArray()) return;
        experience.forEach(el -> {
            if (!(el instanceof ObjectNode exp)) return;
            JsonNode bullets = exp.get("bullets");
            if (bullets != null && bullets.isTextual()) {
                exp.set("bullets", objectMapper.createArrayNode().add(bullets.asText()));
            }
            JsonNode tools = exp.get("tools");
            if (tools != null && tools.isArray()) {
                exp.put("tools", stringifyItems(tools));
            }
        });
    }

    private Map<String, Object> runGenerate(Map<String, String> payload) throws Exception {
        String language = payload.getOrDefault("language", "English");
        String jobId = payload.get("jobId");
        if (jobId == null) {
            return doGenerateManual(payload.get("description"), language);
        }
        try {
            return doGenerate(jobId, language);
        } catch (Exception e) {
            generatedCvManager.markErrorIfAbsent(jobId, language, rateLimiterService.getActiveProvider().name(),
                    buildErrorHtml(e.getMessage()));
            throw e;
        }
    }

    private Map<String, Object> doGenerate(String jobId, String language) throws Exception {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new IllegalStateException("Vacancy not found: " + jobId));
        String description = job.getDescription();
        if (description == null || description.isBlank()) {
            throw new IllegalStateException("Vacancy has no description — refresh it first");
        }
        String masterCv = getMasterCv();
        if (masterCv.isBlank()) {
            throw new IllegalStateException("Master CV on /profile is empty — import or paste it first");
        }

        String prompt = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(DEFAULT_PROMPT);
        String fullPrompt = prompt
                + "\n\nWrite all CV content in " + language + "."
                + "\n\nMASTER CV:\n" + masterCv
                + "\n\nVACANCY:\nTitle: " + nullSafe(job.getTitle())
                + "\nCompany: " + nullSafe(job.getCompany())
                + "\nDescription:\n" + description;

        log.info("CV generate: LLM request for jobId={} ({} chars):\n{}", jobId, fullPrompt.length(), fullPrompt);
        String response = rateLimiterService.getEngine().submit(fullPrompt);
        log.info("CV generate: LLM response for jobId={} ({} chars):\n{}", jobId, response.length(), response);
        String json = stripCodeFence(response);
        CvDocument doc;
        try {
            doc = parse(json);
        } catch (Exception e) {
            log.warn("CV generate: response for {} is not valid CvDocument JSON: {}", jobId, e.getMessage());
            throw new IllegalStateException("LLM returned unparseable CV JSON: " + e.getMessage());
        }
        // Re-serialize the parsed document (not the raw text) so the stored JSON is guaranteed clean.
        String normalized = objectMapper.writeValueAsString(doc);
        String provider = rateLimiterService.getActiveProvider().name();
        generatedCvManager.upsert(jobId, language, normalized, provider);
        renderAndStore(jobId, doc);
        log.info("CV generated for {} ({} chars JSON, provider={})", jobId, normalized.length(), provider);
        return Map.of("jobId", jobId);
    }

    /**
     * Manual analogue of {@link #doGenerate}: builds the same prompt from a pasted description
     * instead of a stored {@link JobPosting}, and returns the generated JSON + rendered HTML
     * straight in the result map (no {@code generated_cvs} row, no jobId — the caller has nothing
     * else to key one by). PDF is rendered separately, on demand, from the returned JSON.
     */
    private Map<String, Object> doGenerateManual(String description, String language) throws Exception {
        if (description == null || description.isBlank()) {
            throw new IllegalStateException("Vacancy description text is required");
        }
        String masterCv = getMasterCv();
        if (masterCv.isBlank()) {
            throw new IllegalStateException("Master CV on /profile is empty — import or paste it first");
        }

        String prompt = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(DEFAULT_PROMPT);
        String fullPrompt = prompt
                + "\n\nWrite all CV content in " + language + "."
                + "\n\nMASTER CV:\n" + masterCv
                + "\n\nVACANCY:\nDescription:\n" + description;

        log.info("CV generate (manual): LLM request ({} chars):\n{}", fullPrompt.length(), fullPrompt);
        String response = rateLimiterService.getEngine().submit(fullPrompt);
        log.info("CV generate (manual): LLM response ({} chars):\n{}", response.length(), response);
        String json = stripCodeFence(response);
        CvDocument doc;
        try {
            doc = parse(json);
        } catch (Exception e) {
            log.warn("CV generate (manual): response is not valid CvDocument JSON: {}", e.getMessage());
            throw new IllegalStateException("LLM returned unparseable CV JSON: " + e.getMessage());
        }
        String normalized = objectMapper.writeValueAsString(doc);
        String html = renderService.renderHtml(doc);
        log.info("CV generated (manual): {} chars JSON, provider={}", normalized.length(), rateLimiterService.getActiveProvider());
        return Map.of("contentJson", normalized, "html", html);
    }

    /**
     * Renders {@code doc} to HTML and PDF and persists both onto the {@code generated_cvs} row.
     * A render failure is logged but never fails the caller — the JSON is already stored, and the
     * view/download endpoints fall back to rendering on demand.
     */
    public void renderAndStore(String jobId, CvDocument doc) {
        try {
            String html = renderService.renderHtml(doc);
            byte[] pdf = renderService.renderPdf(doc);
            generatedCvManager.updateRendered(jobId, html, pdf);
        } catch (Exception e) {
            log.warn("Failed to render/store CV HTML+PDF for {}: {}", jobId, e.getMessage());
        }
    }

    private String stripCodeFence(String text) {
        Matcher m = CODE_FENCE.matcher(text);
        return m.find() ? m.group(1) : text.trim();
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }

    /** Stand-in "CV" HTML for a failed generation — stored on the {@code generated_cvs} row (status ERROR) and served by {@code /cv-generate/html} in place of a real CV; no PDF is ever produced for it. */
    private String buildErrorHtml(String errorMessage) {
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>CV generation failed</title>"
                + "<style>body{font-family:sans-serif;padding:2rem;color:#212529;background:#fff}"
                + ".err-box{border:1px solid #dc3545;background:#f8d7da;border-radius:6px;padding:1.5rem;max-width:640px}"
                + "h2{color:#842029;margin-top:0}code{white-space:pre-wrap;word-break:break-word;display:block;margin-top:.5rem}</style>"
                + "</head><body><div class=\"err-box\"><h2>CV generation failed</h2>"
                + "<p>The LLM did not return a usable CV for this vacancy — no PDF is available.</p>"
                + "<p><strong>Error:</strong><code>" + escapeHtml(nullSafe(errorMessage)) + "</code></p>"
                + "</div></body></html>";
    }

    private String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
