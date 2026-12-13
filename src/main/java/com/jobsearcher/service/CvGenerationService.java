package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.GeneratedCvBaseManager;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.manager.ManualCvGenerationManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.model.GeneratedCvBase;
import com.jobsearcher.model.ManualCvGeneration;
import com.jobsearcher.model.KnowledgeBankEntry;
import com.jobsearcher.model.KnowledgeBankSource;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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

    /** Per-request-type model override for CV generation — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. */
    public static final String MODEL_OVERRIDE_KEY = "cv_generate_model_override";

    /**
     * `js_properties` boolean toggle (default {@code false}/absent = off) gating the optional
     * drafter/reviewer second LLM pass — see {@link #maybeReview}. Off by default because it
     * doubles LLM quota usage per generation; edited from `/cv`'s "CV Generation — prompt" card
     * via the same {@code /api/cv-generate-settings} GET/PUT pair that owns {@link #PROMPT_KEY}.
     */
    public static final String REVIEWER_ENABLED_KEY = "cv_generate_reviewer_enabled";

    /** Same fence-stripping as {@code CvMatchService} — models sometimes wrap JSON in ``` despite instructions. */
    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    public static final String PROFILE_TEXT_KEY = "candidate_profile_text";

    /**
     * `js_properties` key holding the reviewer-pass instruction — user-editable on {@code /cv} (the
     * "Reviewer pass — prompt" field inside the "CV Generation — prompt" card), exactly like
     * {@link #PROMPT_KEY}, and falling back to {@code default-values.yml}'s
     * {@code cv_generate_reviewer_prompt} ({@link DefaultValuesConfig#getCvGenerateReviewerPrompt()})
     * when unset or blank. Only consulted when {@link #REVIEWER_ENABLED_KEY} is on (see
     * {@link #maybeReview}). The prompt asks the model to critique the drafted {@link CvDocument}
     * against the master CV + vacancy description for fabricated/unsupported claims, missed relevant
     * experience, and schema/formatting issues, then return either the same JSON unchanged (if it
     * passes) or a corrected document in the exact same {@link CvDocument} schema — nothing but the
     * JSON, so the reviewer's response parses through the same
     * {@link #stripCodeFence}+{@link #parse} path as the drafter's. Whoever edits it must keep that
     * "JSON only, identical schema" instruction: a reviewer answer that doesn't parse is discarded
     * and the unreviewed draft is kept.
     */
    public static final String REVIEWER_PROMPT_KEY = "cv_generate_reviewer_prompt";

    /**
     * `js_properties` key holding the clarification contract — user-editable on {@code /cv} (the
     * "Clarification prompt" field inside the "CV Generation — prompt" card), exactly like
     * {@link #PROMPT_KEY}, and falling back to {@code default-values.yml}'s
     * {@code cv_generate_clarification_prompt}
     * ({@link DefaultValuesConfig#getCvGenerateClarificationPrompt()}) when unset or blank. Appended
     * to the generation prompt on every run. It tells the model that if — and only if — it genuinely
     * cannot confidently and unambiguously map a specific technology/framework/tool from the vacancy
     * onto a specific project or role in the MASTER CV, and guessing would risk misrepresenting the
     * candidate, it must NOT guess or fabricate; instead of a CV document it must return EXACTLY the
     * clarification JSON and nothing else. This is meant to be rare — almost every vacancy should
     * still produce a normal CV. Each entry names both the specific MASTER CV project/role it's
     * asking about and the specific skill, so the resolved answer can be filed into the
     * {@link KnowledgeBankManager knowledge bank} as a reusable
     * {@code (project, skill) -> description} fact rather than a loose Q&amp;A pair.
     *
     * <p>Whoever edits this text must preserve the exact {@code {"clarifications":[{"project","skill","question"}]}}
     * JSON contract: {@link #extractClarificationsJson} hard-parses that shape, so a prompt that
     * stops requesting it silently loses the "ask instead of guess" path (the answer would be parsed
     * as a CV document, or fail as unparseable).
     */
    public static final String CLARIFICATION_PROMPT_KEY = "cv_generate_clarification_prompt";

    /**
     * `js_properties` key holding the vacancy-neutral "base document" prompt — user-editable on
     * {@code /cv} (the "Base CV — prompt" field inside the "CV Generation — prompt" card), exactly
     * like {@link #PROMPT_KEY}, falling back to {@code default-values.yml}'s
     * {@code cv_generate_base_prompt} ({@link DefaultValuesConfig#getCvGenerateBasePrompt()}). Only
     * consulted when {@link #OPTIMIZED_ENABLED_KEY} is on — see {@link #buildBaseDocument}. Converts
     * the Master CV + confirmed Knowledge Bank into the canonical {@link CvDocument} schema ONCE per
     * {@code (masterCv, knowledgeBank, prompt)} state (cached in {@link GeneratedCvBaseManager}),
     * instead of on every vacancy — the whole point of the optimized path.
     */
    public static final String BASE_PROMPT_KEY = "cv_generate_base_prompt";

    /**
     * `js_properties` key holding the per-vacancy "patch" prompt — user-editable on {@code /cv}
     * alongside {@link #BASE_PROMPT_KEY}, falling back to {@code default-values.yml}'s
     * {@code cv_generate_patch_prompt} ({@link DefaultValuesConfig#getCvGeneratePatchPrompt()}).
     * Produces a small {@link CvPatch} JSON (summary/roles additions, missing-skill injections, a
     * handful of requirement bullets) instead of a full {@link CvDocument} — see {@link #buildPatch}.
     */
    public static final String PATCH_PROMPT_KEY = "cv_generate_patch_prompt";

    /**
     * `js_properties` boolean toggle (default {@code false}/absent = off) gating the base+patch
     * optimized generation path ({@link #buildBaseDocument} + {@link #buildPatch} +
     * {@link #mergeBaseAndPatch}) in place of the single full-document LLM call
     * ({@link #doGenerateFull}/{@link #doGenerateManualFull}). Cuts per-vacancy LLM input (no full
     * Master CV/Knowledge Bank dump — only a condensed base summary) and output (a small patch
     * instead of the whole CV) once the base is cached, at the cost of the base build itself (one
     * extra LLM call the first time a given Master CV/Knowledge Bank/prompt state is used). Any
     * failure in the optimized path (unparseable base/patch, cache/DB error) transparently falls
     * back to the legacy single-call path for that generation — see {@link #doGenerate}.
     */
    public static final String OPTIMIZED_ENABLED_KEY = "cv_generate_optimized_enabled";

    /**
     * Skill-group category the optimized patch path files vector-matched-but-unstated vacancy skills
     * under (see {@link #injectVectorMatchedSkills}) — reused verbatim if the base document already
     * has a group with this name, else created fresh at the end of the skills list.
     */
    private static final String VECTOR_SKILLS_CATEGORY = "Key Skills";

    private final RateLimiterService rateLimiterService;
    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final ModelOverrideManager modelOverrideManager;
    private final GeneratedCvManager generatedCvManager;
    private final ManualCvGenerationManager manualCvGenerationManager;
    private final KnowledgeBankManager knowledgeBankManager;
    private final GeneratedCvBaseManager generatedCvBaseManager;
    private final CvRenderService renderService;
    private final DefaultValuesConfig defaultValuesConfig;
    private final VacancyDescriptionRefresher descriptionRefresher;
    private final VectorMatchService vectorMatchService;
    private final CvDocumentValidator documentValidator;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** {@code generated_cvs.provider} / {@code content_json.source} marker of a ready PDF attached as-is (no template render). */
    public static final String DIRECT_ATTACH_SOURCE = "DIRECT_ATTACH";
    /** Metadata keys of a direct-attach row's {@code content_json} (see {@link #attachPdf}). */
    private static final String META_NAME = "name";
    private static final String META_FILE = "file";
    private static final String META_SOURCE = "source";
    /** A rendered {@link CvDocument}'s required section — never present in direct-attach metadata. */
    private static final String CV_SECTION_EXPERIENCE = "experience";
    private static final String PDF_MAGIC = "%PDF-";
    private static final String DEFAULT_LANGUAGE = "English";

    /** Result of {@link #buildPatch}: either a normal {@link CvPatch}, or (mutually exclusive) a raised clarifications JSON — same short-circuit shape as the legacy path's {@link #extractClarificationsJson}. */
    private record PatchResult(CvPatch patch, String clarificationsJson) {}

    /** A single clarification question the LLM raised when it could not confidently map a vacancy skill onto a specific master-CV project. */
    public record ClarificationQuestion(String project, String skill, String question) {}

    /** One candidate answer submitted back via {@link #answerClarifications}, paired to the pending question it resolves by {@code (project, skill)}. */
    public record AnswerEntry(String project, String skill, String answer) {}

    public CvGenerationService(RateLimiterService rateLimiterService,
                               JobPostingManager jobPostingManager,
                               JsPropertyManager jsPropertyManager,
                               ModelOverrideManager modelOverrideManager,
                               GeneratedCvManager generatedCvManager,
                               ManualCvGenerationManager manualCvGenerationManager,
                               KnowledgeBankManager knowledgeBankManager,
                               GeneratedCvBaseManager generatedCvBaseManager,
                               CvRenderService renderService,
                               DefaultValuesConfig defaultValuesConfig,
                               VacancyDescriptionRefresher descriptionRefresher,
                               VectorMatchService vectorMatchService,
                               CvDocumentValidator documentValidator) {
        this.rateLimiterService = rateLimiterService;
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.modelOverrideManager = modelOverrideManager;
        this.generatedCvManager = generatedCvManager;
        this.manualCvGenerationManager = manualCvGenerationManager;
        this.knowledgeBankManager = knowledgeBankManager;
        this.generatedCvBaseManager = generatedCvBaseManager;
        this.renderService = renderService;
        this.defaultValuesConfig = defaultValuesConfig;
        this.descriptionRefresher = descriptionRefresher;
        this.vectorMatchService = vectorMatchService;
        this.documentValidator = documentValidator;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.CV_GENERATE, this::runGenerate);
    }

    /** The master CV text from `/profile`; blank means generation cannot run. */
    public String getMasterCv() {
        return jsPropertyManager.findById(PROFILE_TEXT_KEY).map(JsProperty::getValue).orElse("");
    }

    /** Whether the optional drafter/reviewer second pass is enabled ({@link #REVIEWER_ENABLED_KEY}); default off. */
    public boolean isReviewerEnabled() {
        return jsPropertyManager.findById(REVIEWER_ENABLED_KEY).map(JsProperty::getValue)
                .map(Boolean::parseBoolean).orElse(false);
    }

    /** Whether the base+patch optimized generation path ({@link #OPTIMIZED_ENABLED_KEY}) is on; default off. */
    public boolean isOptimizedEnabled() {
        return jsPropertyManager.findById(OPTIMIZED_ENABLED_KEY).map(JsProperty::getValue)
                .map(Boolean::parseBoolean).orElse(false);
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
        log.info("CV generate queued: jobId={}, language={}", jobId, language);
        Map<String, String> payload = new HashMap<>();
        payload.put("jobId", jobId);
        payload.put("language", language);
        payload.put("source", "webapp:CvGenerationService#enqueue (per-vacancy Generate CV button)");
        putOverride(payload);
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.CV_GENERATE, payload);
    }

    /**
     * Enqueues generation from a manually-pasted vacancy description instead of a stored
     * {@link JobPosting} — the manual analogue on `/vacancies` for a vacancy the app hasn't
     * scraped (or whose description is missing). Not tied to any jobId: the poll result carries
     * the generated {@code contentJson}/{@code html} directly (see {@link #doGenerateManual})
     * rather than being looked up afterward via {@link GeneratedCvManager}, and nothing is
     * persisted to the {@code generated_cvs} table — {@link #doGenerateManual} caches the result
     * in {@code manual_cv_generations} instead (see {@link #findCachedManual}).
     */
    public String enqueueManual(String description, String language) {
        log.info("CV generate (manual) queued: language={}, descriptionLength={}",
                language, description == null ? 0 : description.length());
        Map<String, String> payload = new HashMap<>();
        payload.put("description", description);
        payload.put("language", language);
        payload.put("source", "webapp:CvGenerationService#enqueueManual (\"Generate CV from pasted vacancy text\" modal)");
        putOverride(payload);
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.CV_GENERATE, payload);
    }

    /**
     * A previously generated result for this exact (description, language) pair, if any — lets the
     * "Generate CV from pasted vacancy text" modal skip the LLM call entirely on re-open when the
     * pasted text hasn't changed. See {@link ManualCvGenerationManager}.
     */
    public Optional<ManualCvGeneration> findCachedManual(String description, String language) {
        return manualCvGenerationManager.findCached(description, language);
    }

    /** Deletes the cached result for this (description, language) pair — the pasted-text "Clear" button's DB counterpart. */
    public void clearCachedManual(String description, String language) {
        manualCvGenerationManager.clear(description, language);
    }

    /**
     * Submits candidate answers to a vacancy's pending clarifications and re-triggers a fresh
     * generation. For each answered (project, skill) pair it pairs the answer back with its original
     * question text — read from the current {@code generated_cvs.pending_clarifications} JSON — and
     * writes TWO knowledge-bank rows for it, then clears the pending column and re-enqueues a normal
     * generation via {@link #enqueue}:
     * <ul>
     *   <li>an immediately-confirmed row via {@link KnowledgeBankManager#upsert} with source
     *       {@code DIALOGUE} — this is what makes the raw answer usable by the regeneration kicked off at
     *       the end of this very method, so it must not wait on a dialogue; re-answering the same
     *       project/skill later overwrites it rather than duplicating;</li>
     *   <li>a {@code DRAFT} row via {@link KnowledgeBankManager#createDraft}, queued for the app-wide AI
     *       assistant to deepen through a {@code KnowledgeBankDialogueService} dialogue so future
     *       generations for this project/skill get the richer, vacancy-grounded version.</li>
     * </ul>
     * Two rows per answer is intentional, not a dedup bug — see {@link KnowledgeBankEntry#getJobId()}:
     * multiple confirmed results legitimately accumulate per (project, skill).
     *
     * <p>Returns the new poll id — the caller (the chat widget) keeps polling in place, since a fresh
     * {@code NEEDS_INPUT} is a legitimate next round, not an error. A blank/absent language falls back to
     * whatever the pending row was created with.
     */
    public String answerClarifications(String jobId, String language, List<AnswerEntry> answers) {
        GeneratedCv cv = generatedCvManager.findByJobId(jobId)
                .orElseThrow(() -> new IllegalStateException("No generated CV row for " + jobId));
        List<ClarificationQuestion> pending = parsePendingClarifications(jobId, cv.getPendingClarifications());
        if (answers != null) {
            // Same vacancy for every answer in the batch — snapshot its text once, not per answer.
            String vacancyText = jobPostingManager.findByJobId(jobId).map(JobPosting::getDescription).orElse(null);
            for (AnswerEntry a : answers) {
                if (a.answer() == null || a.answer().isBlank()) continue;
                String question = pending.stream()
                        .filter(q -> eq(q.project(), a.project()) && eq(q.skill(), a.skill()))
                        .map(ClarificationQuestion::question)
                        .findFirst().orElse("");
                knowledgeBankManager.upsert(a.project(), a.skill(), a.answer(), question,
                        KnowledgeBankSource.DIALOGUE, jobId);
                knowledgeBankManager.createDraft(a.project(), null, a.skill(), a.answer(), question,
                        KnowledgeBankSource.DIALOGUE, jobId, vacancyText);
            }
        }
        generatedCvManager.clearPendingClarifications(jobId);
        String effectiveLanguage = (language != null && !language.isBlank()) ? language : cv.getLanguage();
        return enqueue(jobId, effectiveLanguage);
    }

    /** Case-insensitive, null-safe equality — used to match a submitted answer back to its pending question by (project, skill). */
    private boolean eq(String a, String b) {
        return nullSafe(a).equalsIgnoreCase(nullSafe(b));
    }

    /**
     * The confirmed knowledge bank (excludes {@code DRAFT} rows still mid-dialogue), appended after
     * the MASTER CV as authoritative ground truth so the model never re-asks or fabricates these;
     * empty string when there's nothing confirmed yet. Prefers each entry's dialogue-synthesized
     * {@link KnowledgeBankEntry#getAiAssistantResult()} over the raw {@link KnowledgeBankEntry#getDescription()}
     * when present — only rows that finished a {@code KnowledgeBankDialogueService} dialogue ever
     * populate it, so legacy entries and the CV-generation chat's instantly-confirmed rows fall through
     * to {@code description} exactly as before.
     */
    private String knowledgeBankBlock() {
        List<KnowledgeBankEntry> entries = knowledgeBankManager.findAllConfirmed();
        if (entries.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(
                "\n\nKNOWLEDGE BANK (candidate-confirmed skill usage per project — authoritative, do not ask about these again):\n");
        String currentProject = null;
        for (KnowledgeBankEntry e : entries) {
            String project = nullSafe(e.getProject());
            if (!project.equals(currentProject)) {
                currentProject = project;
                sb.append("Project: ").append(project).append("\n");
            }
            String text = e.getAiAssistantResult() != null && !e.getAiAssistantResult().isBlank()
                    ? e.getAiAssistantResult() : nullSafe(e.getDescription());
            sb.append("  - ").append(nullSafe(e.getSkill())).append(": ").append(text).append("\n");
        }
        return sb.toString();
    }

    /**
     * If {@code json} is a JSON object carrying a non-empty {@code clarifications} array (the model
     * declining to guess — see {@link #CLARIFICATION_PROMPT_KEY}), returns that list of
     * {@link ClarificationQuestion} re-serialized to a JSON string; otherwise (a normal CV document, or
     * anything unparseable) returns {@code null} so the caller proceeds to normal {@link #parse}.
     */
    private String extractClarificationsJson(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode arr = root.get("clarifications");
            if (arr == null || !arr.isArray() || arr.isEmpty()) return null;
            List<ClarificationQuestion> questions = new ArrayList<>();
            for (JsonNode n : arr) {
                String question = n.path("question").asText("");
                if (question.isBlank()) continue;
                questions.add(new ClarificationQuestion(n.path("project").asText(""), n.path("skill").asText(""), question));
            }
            if (questions.isEmpty()) return null;
            return objectMapper.writeValueAsString(questions);
        } catch (Exception e) {
            // Not a clarifications object (e.g. unparseable text) — let the normal CvDocument parse handle it.
            return null;
        }
    }

    /** Reads the pending {@code [{"project","skill","question"}]} JSON back into a list, so a submitted answer can be paired with its original question by (project, skill). */
    private List<ClarificationQuestion> parsePendingClarifications(String jobId, String pendingJson) {
        List<ClarificationQuestion> result = new ArrayList<>();
        if (pendingJson == null || pendingJson.isBlank()) return result;
        try {
            JsonNode arr = objectMapper.readTree(pendingJson);
            if (arr.isArray()) {
                for (JsonNode n : arr) {
                    result.add(new ClarificationQuestion(n.path("project").asText(""), n.path("skill").asText(""), n.path("question").asText("")));
                }
            }
        } catch (Exception e) {
            log.warn("Could not parse pending clarifications JSON for {}: {}", jobId, e.getMessage());
        }
        return result;
    }

    /**
     * Parses {@code contentJson} as a {@link CvDocument}, throwing if it doesn't match the schema.
     * First runs {@link #normalizeCvJson} over the raw tree — despite the schema spelled out in
     * the active prompt, models occasionally return {@code skills}/{@code education} in a
     * slightly different (but unambiguously recoverable) shape, e.g. a bare object instead of a
     * one-element array, or a map of category→items instead of {@code {category, items}} objects.
     */
    public CvDocument parse(String contentJson) throws Exception {
        JsonNode root = objectMapper.readTree(contentJson);
        normalizeCvJson(root);
        return objectMapper.treeToValue(root, CvDocument.class);
    }

    /**
     * Attaches a Tailored CV to {@code targetJobId} without an LLM call — either by copying an
     * already-generated CV from {@code sourceJobId} ({@link GeneratedCvManager#attachExistingCv}) or by
     * taking already-authored JSON directly ({@code contentJsonOverride}, e.g. handed over by an
     * external MCP client that generated it itself). Exactly one of the two must be given. Either way,
     * the resulting document's {@code vacancy_title} is patched to {@code targetJobId}'s own title (when
     * known and different) before the HTML/PDF pair is (re-)rendered and stored via
     * {@link #renderAndStore}, so a copied CV's PDF filename/heading reflects the vacancy it now belongs
     * to rather than the one it was originally generated for.
     */
    public GeneratedCv attachCv(String targetJobId, String sourceJobId, String contentJsonOverride, String language) throws Exception {
        GeneratedCv cv;
        if (contentJsonOverride != null && !contentJsonOverride.isBlank()) {
            // Validates shape and completeness before persisting — a partial JSON must never reach the renderer.
            validateCompleteDocument(parse(contentJsonOverride));
            cv = generatedCvManager.upsert(targetJobId, effectiveLanguage(language), contentJsonOverride, "MCP_EXTERNAL");
        } else {
            if (sourceJobId == null || sourceJobId.isBlank()) {
                throw new IllegalArgumentException("sourceJobId or contentJson is required");
            }
            cv = generatedCvManager.attachExistingCv(targetJobId, sourceJobId)
                    .orElseThrow(() -> new IllegalStateException("No generated CV found for sourceJobId " + sourceJobId));
            // A directly-attached PDF has no renderable content — the copied PDF bytes are the CV.
            if (DIRECT_ATTACH_SOURCE.equals(cv.getProvider())) return cv;
        }

        CvDocument doc = parse(cv.getContentJson());
        validateCompleteDocument(doc);
        String targetTitle = jobPostingManager.findByJobId(targetJobId).map(JobPosting::getTitle).orElse(null);
        if (targetTitle != null && !targetTitle.equals(doc.vacancyTitle())) {
            doc = new CvDocument(doc.name(), doc.title(), doc.contacts(), doc.summary(), doc.experienceAndRoles(),
                    doc.skills(), doc.experience(), doc.education(), targetTitle);
            generatedCvManager.updateContent(targetJobId, objectMapper.writeValueAsString(doc));
        }
        renderAndStore(targetJobId, doc);
        return generatedCvManager.findByJobId(targetJobId).orElseThrow();
    }

    /**
     * Attaches an already-finalized PDF (e.g. a master/tailored CV file from disk) to {@code targetJobId}
     * as-is, bypassing the Thymeleaf renderer. Stores the bytes on {@code generated_cvs.pdf_bytes} with a
     * minimal metadata {@code content_json} ({@code name}, {@code file}, {@code source=DIRECT_ATTACH}) and
     * provider {@link #DIRECT_ATTACH_SOURCE}, so later flows know not to re-render it. The PDF must be a
     * parseable PDF whose extracted text clears the {@link CvRenderService#verifyAts} blank floor.
     */
    public GeneratedCv attachPdf(String targetJobId, byte[] pdfBytes, String filename, String candidateName, String language)
            throws Exception {
        if (pdfBytes == null || pdfBytes.length < PDF_MAGIC.length()
                || !PDF_MAGIC.equals(new String(pdfBytes, 0, PDF_MAGIC.length(), StandardCharsets.US_ASCII))) {
            throw new IllegalArgumentException("pdf is missing or not a PDF file");
        }
        if (filename == null || filename.isBlank()) {
            throw new IllegalArgumentException("filename is required with a direct PDF attachment");
        }
        CvDocument nameOnly = new CvDocument(candidateName, null, null, null, null, null, null, null, null);
        CvRenderService.AtsResult ats = renderService.verifyAts(nameOnly, pdfBytes);
        if (ats.blank()) {
            throw new IllegalArgumentException("Attached PDF rejected: " + ats.warning());
        }

        Map<String, String> meta = new LinkedHashMap<>();
        meta.put(META_NAME, candidateName);
        meta.put(META_FILE, filename);
        meta.put(META_SOURCE, DIRECT_ATTACH_SOURCE);
        generatedCvManager.upsert(targetJobId, effectiveLanguage(language), objectMapper.writeValueAsString(meta),
                DIRECT_ATTACH_SOURCE);
        generatedCvManager.updateRendered(targetJobId, directAttachHtml(targetJobId, filename), pdfBytes, ats.warning());
        return generatedCvManager.findByJobId(targetJobId).orElseThrow();
    }

    /** Throws {@link IllegalArgumentException} unless {@code doc} has a name, summary, skills and experience — see {@link CvDocumentValidator}. */
    public void validateCompleteDocument(CvDocument doc) {
        documentValidator.validateComplete(doc);
    }

    private String effectiveLanguage(String language) {
        return (language != null && !language.isBlank()) ? language : DEFAULT_LANGUAGE;
    }

    /**
     * True when {@code cv} is a directly-attached ready-made PDF ({@link #attachPdf}) — its
     * {@code content_json} is metadata only, so it must never be parsed as a {@link CvDocument} and re-rendered.
     * Rows written before the {@code source} marker existed are recognized by a {@code file} key with no CV sections.
     */
    public boolean isDirectAttach(GeneratedCv cv) {
        if (DIRECT_ATTACH_SOURCE.equals(cv.getProvider())) return true;
        if (cv.getContentJson() == null) return false;
        try {
            JsonNode root = objectMapper.readTree(cv.getContentJson());
            if (root == null) return false;
            return DIRECT_ATTACH_SOURCE.equals(root.path(META_SOURCE).asText(null))
                    || (root.hasNonNull(META_FILE) && !root.has(CV_SECTION_EXPERIENCE));
        } catch (Exception e) {
            return false;
        }
    }

    /** Viewer HTML for a directly-attached PDF row, rebuilt from its metadata without touching the stored PDF. */
    public String directAttachViewerHtml(GeneratedCv cv) {
        String filename = null;
        try {
            filename = objectMapper.readTree(cv.getContentJson()).path(META_FILE).asText(null);
        } catch (Exception ignored) {
            // Malformed metadata — fall back to the job id as the viewer title.
        }
        return directAttachHtml(cv.getJobId(), filename == null || filename.isBlank() ? cv.getJobId() : filename);
    }

    /** Stand-in HTML for a directly-attached PDF (nothing to render) — links to the stored PDF. */
    private String directAttachHtml(String jobId, String filename) {
        String pdfUrl = "/cv-generate/pdf?jobId=" + URLEncoder.encode(jobId, StandardCharsets.UTF_8);
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>" + escapeHtml(filename) + "</title></head>"
                + "<body style=\"margin:0\"><embed src=\"" + pdfUrl + "\" type=\"application/pdf\" "
                + "style=\"width:100%;height:100vh;border:0\"></body></html>";
    }

    private void normalizeCvJson(JsonNode root) {
        if (!(root instanceof ObjectNode obj)) return;
        normalizeSkills(obj);
        normalizeEducation(obj);
        normalizeExperienceAndRoles(obj);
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

    /** {@code experience_and_roles} must be {@code [string]}; tolerates a single bare string. */
    private void normalizeExperienceAndRoles(ObjectNode obj) {
        JsonNode field = obj.get("experience_and_roles");
        if (field == null || field.isNull()) return;
        ArrayNode result = objectMapper.createArrayNode();
        if (field.isArray()) {
            field.forEach(el -> result.add(flattenToText(el)));
        } else {
            result.add(flattenToText(field));
        }
        obj.set("experience_and_roles", result);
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
            generatedCvManager.markErrorIfAbsent(jobId, language, engine.getProviderId().name(),
                    buildErrorHtml(e.getMessage()));
            throw e;
        }
    }

    /**
     * Dispatches to the optimized base+patch path when {@link #isOptimizedEnabled()}, falling back to
     * {@link #doGenerateFull} — the original single full-document LLM call — both on the flag being
     * off and on ANY failure of the optimized path (unparseable base/patch, cache/DB error): a bug or
     * a model hiccup in the new path must never break CV generation, it must just cost what the old
     * path always cost. {@code NEEDS_INPUT} clarification results from the optimized path are a
     * normal outcome, not a failure, and are returned as-is (not treated as a reason to fall back).
     */
    private Map<String, Object> doGenerate(String jobId, String language, LLMAbstractEngine engine, String model) throws Exception {
        if (isOptimizedEnabled()) {
            try {
                return doGenerateOptimized(jobId, language, engine, model);
            } catch (Exception e) {
                log.warn("CV generate: optimized path failed for jobId={}, falling back to full-document generation: {}", jobId, e.getMessage());
            }
        }
        return doGenerateFull(jobId, language, engine, model);
    }

    private Map<String, Object> doGenerateFull(String jobId, String language, LLMAbstractEngine engine, String model) throws Exception {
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

        String prompt = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getCvGeneratePrompt());
        String clarificationGuide = jsPropertyManager.findById(CLARIFICATION_PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getCvGenerateClarificationPrompt());
        String fullPrompt = prompt
                + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\n" + clarificationGuide
                + "\n\nWrite all CV content in " + language + "."
                + "\n\nMASTER CV:\n" + masterCv
                + knowledgeBankBlock()
                + "\n\nVACANCY:\nTitle: " + nullSafe(job.getTitle())
                + "\nCompany: " + nullSafe(job.getCompany())
                + "\nDescription:\n" + PromptSafety.wrapUntrusted(description);

        log.info("CV generate: LLM request for jobId={} ({} chars):\n{}", jobId, fullPrompt.length(), fullPrompt);
        String response = engine.submitFrom(fullPrompt, model);
        log.info("CV generate: LLM response for jobId={} ({} chars):\n{}", jobId, response.length(), response);
        String json = stripCodeFence(response);

        // The model may decline to guess and instead ask the candidate to clarify — short-circuit
        // into a NEEDS_INPUT row (no CV parsed/rendered) so the UI can collect answers later.
        String clarificationsJson = extractClarificationsJson(json);
        if (clarificationsJson != null) {
            String provider = engine.getProviderId().name();
            generatedCvManager.clearPendingClarifications(jobId);
            generatedCvManager.markNeedsInput(jobId, language, provider, clarificationsJson);
            log.info("CV generate: LLM requested clarifications for jobId={}: {}", jobId, clarificationsJson);
            return Map.of("jobId", jobId,
                    RateLimiterService.NEEDS_INPUT_SENTINEL_KEY, true,
                    "clarifications", clarificationsJson);
        }

        CvDocument doc;
        try {
            doc = parse(json);
        } catch (Exception e) {
            log.warn("CV generate: response for {} is not valid CvDocument JSON: {}", jobId, e.getMessage());
            throw new IllegalStateException("LLM returned unparseable CV JSON: " + e.getMessage());
        }
        // Optional second (reviewer) pass — critiques/improves the draft when enabled, else no-op.
        doc = maybeReview(doc, masterCv, description, language, "jobId=" + jobId, engine);
        // Re-serialize the parsed document (not the raw text) so the stored JSON is guaranteed clean.
        validateCompleteDocument(doc);
        String normalized = objectMapper.writeValueAsString(doc);
        String provider = engine.getProviderId().name();
        generatedCvManager.upsert(jobId, language, normalized, provider);
        renderAndStore(jobId, doc);
        log.info("CV generated for {} ({} chars JSON, provider={})", jobId, normalized.length(), provider);
        return Map.of("jobId", jobId);
    }

    /**
     * Manual analogue of {@link #doGenerate}: builds the same prompt from a pasted description
     * instead of a stored {@link JobPosting}, and returns the generated JSON + rendered HTML
     * straight in the result map (no {@code generated_cvs} row, no jobId — the caller has nothing
     * else to key one by). PDF is rendered separately, on demand, from the returned JSON. The result
     * is also cached via {@link #manualCvGenerationManager} keyed by (description, language), so a
     * later call with the exact same pair can be served from {@link #findCachedManual} instead of
     * hitting the LLM again — the caller (see {@code CvGenerateController}) checks that cache first.
     */
    private Map<String, Object> doGenerateManual(String description, String language, LLMAbstractEngine engine, String model) throws Exception {
        if (isOptimizedEnabled()) {
            try {
                return doGenerateManualOptimized(description, language, engine, model);
            } catch (Exception e) {
                log.warn("CV generate (manual): optimized path failed, falling back to full-document generation: {}", e.getMessage());
            }
        }
        return doGenerateManualFull(description, language, engine, model);
    }

    private Map<String, Object> doGenerateManualFull(String description, String language, LLMAbstractEngine engine, String model) throws Exception {
        if (description == null || description.isBlank()) {
            throw new IllegalStateException("Vacancy description text is required");
        }
        String masterCv = getMasterCv();
        if (masterCv.isBlank()) {
            throw new IllegalStateException("Master CV on /profile is empty — import or paste it first");
        }

        String prompt = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getCvGeneratePrompt());
        String clarificationGuide = jsPropertyManager.findById(CLARIFICATION_PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getCvGenerateClarificationPrompt());
        String fullPrompt = prompt
                + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\n" + clarificationGuide
                + "\n\nWrite all CV content in " + language + "."
                + "\n\nMASTER CV:\n" + masterCv
                + knowledgeBankBlock()
                + "\n\nVACANCY:\nDescription:\n" + PromptSafety.wrapUntrusted(description);

        log.info("CV generate (manual): LLM request ({} chars):\n{}", fullPrompt.length(), fullPrompt);
        String response = engine.submitFrom(fullPrompt, model);
        log.info("CV generate (manual): LLM response ({} chars):\n{}", response.length(), response);
        String json = stripCodeFence(response);

        // Manual path has no jobId / persisted row — carry the questions straight back in the poll result.
        String clarificationsJson = extractClarificationsJson(json);
        if (clarificationsJson != null) {
            log.info("CV generate (manual): LLM requested clarifications: {}", clarificationsJson);
            return Map.of(RateLimiterService.NEEDS_INPUT_SENTINEL_KEY, true, "clarifications", clarificationsJson);
        }

        CvDocument doc;
        try {
            doc = parse(json);
        } catch (Exception e) {
            log.warn("CV generate (manual): response is not valid CvDocument JSON: {}", e.getMessage());
            throw new IllegalStateException("LLM returned unparseable CV JSON: " + e.getMessage());
        }
        // Optional second (reviewer) pass — critiques/improves the draft when enabled, else no-op.
        doc = maybeReview(doc, masterCv, description, language, "manual", engine);
        String normalized = objectMapper.writeValueAsString(doc);
        String html = renderService.renderHtml(doc);
        log.info("CV generated (manual): {} chars JSON, provider={}", normalized.length(), engine.getProviderId());
        manualCvGenerationManager.save(description, language, normalized, html);
        return Map.of("contentJson", normalized, "html", html);
    }

    /**
     * Optimized per-vacancy path: builds (or reuses the cached) vacancy-neutral base document, then
     * requests only the small vacancy-specific {@link CvPatch} instead of a full re-drafted
     * {@link CvDocument} — see {@link #buildBaseDocument}, {@link #buildPatch},
     * {@link #mergeBaseAndPatch}. Mirrors {@link #doGenerateFull}'s clarification short-circuit,
     * reviewer pass, and storage/render steps exactly, so the two paths are indistinguishable from
     * the caller/UI's point of view.
     */
    private Map<String, Object> doGenerateOptimized(String jobId, String language, LLMAbstractEngine engine, String model) throws Exception {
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

        CvDocument base = buildBaseDocument(masterCv, language, engine, model);
        List<String> vectorMatchedSkills = tryVectorMatchedSkills(job);
        PatchResult patchResult = buildPatch(base, nullSafe(job.getTitle()), nullSafe(job.getCompany()), description, vectorMatchedSkills, language, engine, model);

        if (patchResult.clarificationsJson() != null) {
            String provider = engine.getProviderId().name();
            generatedCvManager.clearPendingClarifications(jobId);
            generatedCvManager.markNeedsInput(jobId, language, provider, patchResult.clarificationsJson());
            log.info("CV generate (optimized): LLM requested clarifications for jobId={}: {}", jobId, patchResult.clarificationsJson());
            return Map.of("jobId", jobId,
                    RateLimiterService.NEEDS_INPUT_SENTINEL_KEY, true,
                    "clarifications", patchResult.clarificationsJson());
        }

        CvDocument doc = mergeBaseAndPatch(base, patchResult.patch());
        doc = stripOptionalMarkers(doc);
        doc = injectVectorMatchedSkills(doc, vectorMatchedSkills);
        doc = maybeReview(doc, masterCv, description, language, "jobId=" + jobId + " (optimized)", engine);
        validateCompleteDocument(doc);
        String normalized = objectMapper.writeValueAsString(doc);
        String provider = engine.getProviderId().name();
        generatedCvManager.upsert(jobId, language, normalized, provider);
        renderAndStore(jobId, doc);
        log.info("CV generated (optimized) for {} ({} chars JSON, provider={})", jobId, normalized.length(), provider);
        return Map.of("jobId", jobId);
    }

    /** Manual analogue of {@link #doGenerateOptimized}, mirroring {@link #doGenerateManualFull}'s result shape (no jobId, cached by (description, language)). */
    private Map<String, Object> doGenerateManualOptimized(String description, String language, LLMAbstractEngine engine, String model) throws Exception {
        if (description == null || description.isBlank()) {
            throw new IllegalStateException("Vacancy description text is required");
        }
        String masterCv = getMasterCv();
        if (masterCv.isBlank()) {
            throw new IllegalStateException("Master CV on /profile is empty — import or paste it first");
        }

        CvDocument base = buildBaseDocument(masterCv, language, engine, model);
        List<String> vectorMatchedSkills = tryVectorMatchedSkillsManual(description);
        PatchResult patchResult = buildPatch(base, "", "", description, vectorMatchedSkills, language, engine, model);

        if (patchResult.clarificationsJson() != null) {
            log.info("CV generate (manual, optimized): LLM requested clarifications: {}", patchResult.clarificationsJson());
            return Map.of(RateLimiterService.NEEDS_INPUT_SENTINEL_KEY, true, "clarifications", patchResult.clarificationsJson());
        }

        CvDocument doc = mergeBaseAndPatch(base, patchResult.patch());
        doc = stripOptionalMarkers(doc);
        doc = injectVectorMatchedSkills(doc, vectorMatchedSkills);
        doc = maybeReview(doc, masterCv, description, language, "manual (optimized)", engine);
        String normalized = objectMapper.writeValueAsString(doc);
        String html = renderService.renderHtml(doc);
        log.info("CV generated (manual, optimized): {} chars JSON, provider={}", normalized.length(), engine.getProviderId());
        manualCvGenerationManager.save(description, language, normalized, html);
        return Map.of("contentJson", normalized, "html", html);
    }

    /**
     * Builds (or returns the cached copy of) the vacancy-neutral base {@link CvDocument} — the
     * Master CV + confirmed Knowledge Bank converted to the canonical schema ONCE per
     * {@code (masterCv, knowledgeBank, prompt)} state, reused across every vacancy for as long as
     * that state doesn't change. See {@link GeneratedCvBaseManager#buildStateHash}.
     */
    private CvDocument buildBaseDocument(String masterCv, String language, LLMAbstractEngine engine, String model) throws Exception {
        String kbBlock = knowledgeBankBlock();
        String basePrompt = jsPropertyManager.findById(BASE_PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getCvGenerateBasePrompt());
        String provider = engine.getProviderId().name();
        String stateHash = generatedCvBaseManager.buildStateHash(masterCv, kbBlock, basePrompt);

        Optional<GeneratedCvBase> cached = generatedCvBaseManager.findCached(stateHash, language, provider);
        if (cached.isPresent()) {
            return parse(cached.get().getContentJson());
        }

        String fullPrompt = basePrompt
                + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\nWrite all CV content in " + language + "."
                + "\n\nMASTER CV:\n" + masterCv
                + kbBlock;

        log.info("CV generate: base-document LLM request ({} chars, stateHash={})", fullPrompt.length(), stateHash);
        String response = engine.submitFrom(fullPrompt, model);
        String json = stripCodeFence(response);
        CvDocument base;
        try {
            base = parse(json);
        } catch (Exception e) {
            throw new IllegalStateException("LLM returned unparseable base CV JSON: " + e.getMessage(), e);
        }
        String normalized = objectMapper.writeValueAsString(base);
        generatedCvBaseManager.save(stateHash, language, provider, normalized);
        log.info("CV generate: base document built and cached ({} chars, stateHash={})", normalized.length(), stateHash);
        return base;
    }

    /**
     * Compact plain-text digest of the base document for the patch prompt — omits bullets (the bulk
     * of the base document) since the patch only needs to know WHAT already exists (roles/skills/
     * projects), not the full prose, to decide what's missing for this vacancy.
     */
    private String buildCondensedBase(CvDocument base) {
        StringBuilder sb = new StringBuilder();
        sb.append("NAME: ").append(nullSafe(base.name())).append("\n");
        sb.append("TITLE: ").append(nullSafe(base.title())).append("\n");
        sb.append("SUMMARY: ").append(nullSafe(base.summary())).append("\n");
        if (base.experienceAndRoles() != null && !base.experienceAndRoles().isEmpty()) {
            sb.append("EXPERIENCE AND ROLES:\n");
            for (String r : base.experienceAndRoles()) sb.append("- ").append(r).append("\n");
        }
        if (base.skills() != null && !base.skills().isEmpty()) {
            sb.append("SKILLS:\n");
            for (CvDocument.SkillGroup g : base.skills()) {
                sb.append(nullSafe(g.category())).append(": ").append(nullSafe(g.items())).append("\n");
            }
        }
        if (base.experience() != null && !base.experience().isEmpty()) {
            sb.append("EXPERIENCE:\n");
            for (CvDocument.Experience exp : base.experience()) {
                sb.append("- ").append(nullSafe(exp.period())).append(" | ").append(nullSafe(exp.role()))
                        .append(", ").append(nullSafe(exp.company()));
                if (exp.customer() != null && !exp.customer().isBlank()) {
                    sb.append(" | Customer: ").append(exp.customer());
                }
                sb.append(" | Tools: ").append(nullSafe(exp.tools())).append("\n");
            }
        }
        if (base.education() != null && !base.education().isEmpty()) {
            sb.append("EDUCATION:\n");
            for (String e : base.education()) sb.append("- ").append(e).append("\n");
        }
        return sb.toString();
    }

    /**
     * Requests the small vacancy-specific {@link CvPatch} against a condensed digest of
     * {@code base} (not the full Master CV/Knowledge Bank — those were already spent building the
     * base). Same clarification short-circuit as the legacy path: if the model can't confidently map
     * a vacancy technology onto a base CV project, it returns the clarifications JSON instead of a
     * patch.
     */
    private PatchResult buildPatch(CvDocument base, String vacancyTitleField, String company, String description,
                                    List<String> vectorMatchedSkills, String language, LLMAbstractEngine engine, String model) throws Exception {
        String patchPrompt = jsPropertyManager.findById(PATCH_PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getCvGeneratePatchPrompt());
        String clarificationGuide = jsPropertyManager.findById(CLARIFICATION_PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getCvGenerateClarificationPrompt());
        String fullPrompt = patchPrompt
                + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\n" + clarificationGuide
                + "\n\nWrite all new text in " + language + "."
                + "\n\nBASE CV SUMMARY:\n" + buildCondensedBase(base)
                + vectorMatchedSkillsBlock(vectorMatchedSkills)
                + "\n\nVACANCY:\nTitle: " + nullSafe(vacancyTitleField)
                + "\nCompany: " + nullSafe(company)
                + "\nDescription:\n" + PromptSafety.wrapUntrusted(description);

        log.info("CV generate: patch LLM request ({} chars)", fullPrompt.length());
        String response = engine.submitFrom(fullPrompt, model);
        String json = stripCodeFence(response);

        String clarificationsJson = extractClarificationsJson(json);
        if (clarificationsJson != null) {
            return new PatchResult(null, clarificationsJson);
        }
        try {
            CvPatch patch = objectMapper.readValue(json, CvPatch.class);
            return new PatchResult(patch, null);
        } catch (Exception e) {
            throw new IllegalStateException("LLM returned unparseable CV patch JSON: " + e.getMessage(), e);
        }
    }

    /**
     * Best-effort, free local pre-match of vacancy skill tags against the candidate's own skill list
     * via {@link VectorMatchService#matchJobSkills} (pgvector cosine similarity, no LLM call) — the
     * result seeds both {@link #vectorMatchedSkillsBlock} (so the patch LLM call doesn't need to spend
     * output re-deriving what's already known) and {@link #injectVectorMatchedSkills} (a guaranteed,
     * exact-wording fallback in case the model omits or paraphrases one). Any failure (no structured
     * skill tags, no candidate skills on {@code /profile}, embedding provider unavailable) degrades to
     * an empty list — this is a cost/ATS-keyword optimization on top of the optimized path, never a
     * reason to fail generation.
     */
    private List<String> tryVectorMatchedSkills(JobPosting job) {
        try {
            return vectorMatchService.matchJobSkills(job).matchedSkills();
        } catch (Exception e) {
            log.info("CV generate: vector skill pre-match unavailable for jobId={}: {}", job.getJobId(), e.getMessage());
            return List.of();
        }
    }

    /** Manual-paste analogue of {@link #tryVectorMatchedSkills}. */
    private List<String> tryVectorMatchedSkillsManual(String description) {
        try {
            return vectorMatchService.matchManualSkills(description).matchedSkills();
        } catch (Exception e) {
            log.info("CV generate (manual): vector skill pre-match unavailable: {}", e.getMessage());
            return List.of();
        }
    }

    /** Prompt block telling the patch LLM which vacancy skills are already confirmed matches — it should focus {@code skills_additions} on genuinely new terms instead of re-deriving the whole list. Empty string (no-op) when the vector pre-match found nothing. */
    private String vectorMatchedSkillsBlock(List<String> vectorMatchedSkills) {
        if (vectorMatchedSkills == null || vectorMatchedSkills.isEmpty()) return "";
        return "\n\nSKILLS ALREADY CONFIRMED AS MATCHING THE CANDIDATE (added automatically in their exact vacancy wording — do NOT restate these in skills_additions, only add genuinely different/missing skills there):\n"
                + String.join(", ", vectorMatchedSkills);
    }

    /**
     * Guaranteed, exact-wording safety net for ATS keyword matching: files every vector-matched
     * vacancy skill (see {@link #tryVectorMatchedSkills}) that isn't already present anywhere in
     * {@code doc}'s skills (case-insensitive substring check) under {@link #VECTOR_SKILLS_CATEGORY} —
     * reusing that category if the base document already has one, else appending a new group. Runs
     * after {@link #mergeBaseAndPatch} so it complements, rather than depends on, whatever the LLM
     * patch itself already added. No-op (returns {@code doc} unchanged) when there's nothing left to
     * add.
     */
    private CvDocument injectVectorMatchedSkills(CvDocument doc, List<String> vectorMatchedSkills) {
        if (vectorMatchedSkills == null || vectorMatchedSkills.isEmpty()) return doc;
        List<CvDocument.SkillGroup> skills = doc.skills() != null ? new ArrayList<>(doc.skills()) : new ArrayList<>();
        String existingItemsLower = skills.stream()
                .map(CvDocument.SkillGroup::items)
                .filter(Objects::nonNull)
                .map(s -> s.toLowerCase(Locale.ROOT))
                .reduce("", (a, b) -> a + ", " + b);
        List<String> toAdd = vectorMatchedSkills.stream()
                .filter(s -> s != null && !s.isBlank())
                .filter(s -> !existingItemsLower.contains(s.toLowerCase(Locale.ROOT)))
                .distinct()
                .toList();
        if (toAdd.isEmpty()) return doc;

        int idx = indexOfCategory(skills, VECTOR_SKILLS_CATEGORY);
        if (idx >= 0) {
            CvDocument.SkillGroup existing = skills.get(idx);
            String merged = nullSafe(existing.items()).isBlank()
                    ? String.join(", ", toAdd)
                    : existing.items() + ", " + String.join(", ", toAdd);
            skills.set(idx, new CvDocument.SkillGroup(existing.category(), merged));
        } else {
            skills.add(new CvDocument.SkillGroup(VECTOR_SKILLS_CATEGORY, String.join(", ", toAdd)));
        }
        return new CvDocument(doc.name(), doc.title(), doc.contacts(), doc.summary(), doc.experienceAndRoles(),
                skills, doc.experience(), doc.education(), doc.vacancyTitle());
    }

    /** Applies a {@link CvPatch} on top of {@code base}, producing the final {@link CvDocument} — pure Java, no LLM call. */
    CvDocument mergeBaseAndPatch(CvDocument base, CvPatch patch) {
        String title = (patch.tailoredTitle() != null && !patch.tailoredTitle().isBlank())
                ? patch.tailoredTitle().trim()
                : base.title();

        String summary;
        if (patch.tailoredSummary() != null && !patch.tailoredSummary().isBlank()) {
            summary = patch.tailoredSummary().trim();
        } else {
            summary = nullSafe(base.summary());
            if (patch.summaryAddition() != null && !patch.summaryAddition().isBlank()) {
                summary = (summary.isBlank() ? "" : summary + " ") + patch.summaryAddition().trim();
            }
        }

        List<String> experienceAndRoles = base.experienceAndRoles() != null
                ? new ArrayList<>(base.experienceAndRoles()) : new ArrayList<>();
        if (patch.rolesAddition() != null && !patch.rolesAddition().isBlank()) {
            experienceAndRoles.add(patch.rolesAddition().trim());
        }

        List<CvDocument.SkillGroup> skills = base.skills() != null
                ? new ArrayList<>(base.skills()) : new ArrayList<>();
        if (patch.skillsAdditions() != null) {
            for (CvPatch.SkillAddition addition : patch.skillsAdditions()) {
                if (addition.items() == null || addition.items().isBlank()) continue;
                int idx = indexOfCategory(skills, addition.category());
                if (idx >= 0) {
                    CvDocument.SkillGroup existing = skills.get(idx);
                    String merged = nullSafe(existing.items()).isBlank()
                            ? addition.items().trim()
                            : existing.items() + ", " + addition.items().trim();
                    skills.set(idx, new CvDocument.SkillGroup(existing.category(), merged));
                } else {
                    skills.add(new CvDocument.SkillGroup(nullSafe(addition.category()), addition.items().trim()));
                }
            }
        }

        List<CvDocument.Experience> experience;
        if (patch.consolidatedExperience() != null && !patch.consolidatedExperience().isEmpty()) {
            experience = new ArrayList<>(patch.consolidatedExperience());
        } else {
            experience = base.experience() != null
                    ? new ArrayList<>(base.experience()) : new ArrayList<>();
        }
        if (patch.requirementBullets() != null) {
            for (CvPatch.RequirementBullet rb : patch.requirementBullets()) {
                if (rb.bullet() == null || rb.bullet().isBlank()) continue;
                int idx = indexOfExperience(experience, rb.hint());
                if (idx >= 0) {
                    CvDocument.Experience existing = experience.get(idx);
                    List<String> bullets = existing.bullets() != null ? new ArrayList<>(existing.bullets()) : new ArrayList<>();
                    bullets.add(rb.bullet().trim());
                    experience.set(idx, new CvDocument.Experience(existing.period(), existing.company(),
                            existing.customer(), existing.role(), bullets, existing.tools()));
                } else {
                    // No matching experience entry — fall back to a standalone highlight bullet rather than dropping it.
                    experienceAndRoles.add(rb.bullet().trim());
                }
            }
        }

        String vacancyTitle = patch.vacancyTitle() != null && !patch.vacancyTitle().isBlank()
                ? patch.vacancyTitle() : base.vacancyTitle();

        return new CvDocument(base.name(), title, base.contacts(), summary, experienceAndRoles,
                skills, experience, base.education(), vacancyTitle);
    }

    /**
     * Removes the base document's {@code **skill**} optional-marker asterisks (deliberately kept
     * through {@link #buildBaseDocument} and {@link #buildPatch} — see {@code cv_generate_base_prompt}
     * rule 4 and {@code cv_generate_patch_prompt} rule 8 — so the patch LLM can detect and act on them)
     * from every experience entry's {@code tools} string. Must run after {@link #mergeBaseAndPatch}:
     * the patch call only ever reads the markers to decide whether to add a bullet, it never rewrites
     * {@code tools} itself, so the asterisks are still there on the merged document and would otherwise
     * leak into the rendered CV verbatim.
     */
    private CvDocument stripOptionalMarkers(CvDocument doc) {
        if (doc.experience() == null) return doc;
        List<CvDocument.Experience> experience = doc.experience().stream()
                .map(exp -> new CvDocument.Experience(exp.period(), exp.company(), exp.customer(), exp.role(),
                        exp.bullets(), exp.tools() == null ? null : exp.tools().replace("**", "")))
                .toList();
        return new CvDocument(doc.name(), doc.title(), doc.contacts(), doc.summary(), doc.experienceAndRoles(),
                doc.skills(), experience, doc.education(), doc.vacancyTitle());
    }

    private int indexOfCategory(List<CvDocument.SkillGroup> skills, String category) {
        if (category == null) return -1;
        for (int i = 0; i < skills.size(); i++) {
            if (category.equalsIgnoreCase(nullSafe(skills.get(i).category()))) return i;
        }
        return -1;
    }

    /** Best-effort match of a patch bullet's free-text "hint" against each experience entry's company/role/customer text. */
    private int indexOfExperience(List<CvDocument.Experience> experience, String hint) {
        if (hint == null || hint.isBlank()) return -1;
        String needle = hint.toLowerCase(Locale.ROOT);
        for (int i = 0; i < experience.size(); i++) {
            CvDocument.Experience exp = experience.get(i);
            String haystack = (nullSafe(exp.company()) + " " + nullSafe(exp.role()) + " " + nullSafe(exp.customer())).toLowerCase(Locale.ROOT);
            String companyLower = nullSafe(exp.company()).toLowerCase(Locale.ROOT);
            if (haystack.contains(needle) || (!companyLower.isBlank() && needle.contains(companyLower))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Optional drafter/reviewer second pass, shared by {@link #doGenerate} and
     * {@link #doGenerateManual}. When {@link #isReviewerEnabled()} is off (the default) this is a
     * no-op returning {@code draft} untouched — so nothing extra is spent unless the user has
     * explicitly enabled it (it doubles LLM quota usage per generation).
     *
     * <p>When on, it makes a second, independent {@code engine.submit(...)} call on the very same
     * {@link LLMAbstractEngine} resolved for the drafter call (the model override's engine, or the
     * globally-active one) — same provider, same shared {@code queueLane} pacing/backoff, a second
     * sequential blocking call on the same worker thread (no separate async path). It calls plain
     * {@code submit} (heaviest of that engine), so the model override only pins the draft's starting
     * model, not the reviewer's. The review prompt bundles the master CV, the vacancy
     * description (still wrapped via {@link PromptSafety#wrapUntrusted}/{@link PromptSafety#INJECTION_GUARD},
     * since it's the same untrusted text) and the drafted {@link CvDocument} re-serialized to JSON,
     * and the reviewer's response is parsed through the same {@link #stripCodeFence}+{@link #parse}
     * routine as the drafter's. On any failure (bad JSON, engine error, etc.) the original
     * {@code draft} is returned and a warning logged — a reviewer failure never blocks or fails the
     * overall generation, since it's a quality enhancement on top of an already-valid draft.
     *
     * @param logLabel short identifier for log lines ({@code "jobId=..."} or {@code "manual"})
     */
    private CvDocument maybeReview(CvDocument draft, String masterCv, String description,
                                   String language, String logLabel, LLMAbstractEngine engine) {
        if (!isReviewerEnabled()) return draft;
        try {
            String draftJson = objectMapper.writeValueAsString(draft);
            String reviewerPrompt = jsPropertyManager.findById(REVIEWER_PROMPT_KEY).map(JsProperty::getValue)
                    .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getCvGenerateReviewerPrompt());
            String reviewPrompt = reviewerPrompt
                    + "\n\n" + PromptSafety.INJECTION_GUARD
                    + "\n\nWrite all CV content in " + language + "."
                    + "\n\nMASTER CV:\n" + masterCv
                    + "\n\nVACANCY DESCRIPTION:\n" + PromptSafety.wrapUntrusted(description)
                    + "\n\nDRAFT CV JSON:\n" + draftJson;

            log.info("CV reviewer: running review pass for {} ({} chars prompt)", logLabel, reviewPrompt.length());
            long start = System.currentTimeMillis();
            String response = engine.submit(reviewPrompt);
            long addedMs = System.currentTimeMillis() - start;
            CvDocument reviewed = parse(stripCodeFence(response));
            boolean changed = !objectMapper.writeValueAsString(reviewed).equals(draftJson);
            log.info("CV reviewer: {} for {} (added latency {} ms, expected — the pass makes a full second LLM call)",
                    changed ? "improved the draft" : "approved the draft as-is", logLabel, addedMs);
            return reviewed;
        } catch (Exception e) {
            log.warn("CV reviewer: review pass failed for {}, keeping the original draft: {}", logLabel, e.getMessage());
            return draft;
        }
    }

    /**
     * Renders {@code doc} to HTML and PDF, runs the passive ATS-readability check on the PDF
     * ({@link CvRenderService#verifyAts}), and persists all three onto the {@code generated_cvs} row.
     * A render failure is logged but never fails the caller — the JSON is already stored, and the
     * view/download endpoints fall back to rendering on demand. The ATS warning (if any) is stored
     * on the row, never blocks anything — it's surfaced as a warning marker on `/vacancies`.
     */
    public void renderAndStore(String jobId, CvDocument doc) {
        validateCompleteDocument(doc);
        try {
            String html = renderService.renderHtml(doc);
            byte[] pdf = renderService.renderPdf(doc);
            CvRenderService.AtsResult ats = renderService.verifyAts(doc, pdf);
            if (ats.blank()) {
                log.warn("ATS check found a blank/unreadable CV render for {}: {}", jobId, ats.warning());
                generatedCvManager.updateRenderedUnusable(jobId, html, pdf, ats.warning());
                return;
            }
            if (ats.warning() != null) {
                log.warn("ATS check flagged generated CV for {}: {}", jobId, ats.warning());
            }
            generatedCvManager.updateRendered(jobId, html, pdf, ats.warning());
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
