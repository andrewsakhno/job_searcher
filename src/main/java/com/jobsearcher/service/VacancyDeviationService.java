package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.AppliedVacancyManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.AppliedVacancy;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Computes a "deviation score" for a vacancy against the candidate's own prior application(s) at
 * the same company: how much more/less demanding or different the current opening is compared to
 * the one(s) already applied to there. Structurally a smaller sibling of {@link CvMatchService} —
 * same persisted-queue idiom ({@link RateLimiterService#enqueuePersisted}, keyed by jobId so a job
 * can only be queued once), same active-engine call ({@link RateLimiterService#getEngine()}), same
 * code-fence-tolerant JSON parsing — but with no per-request model override and no manual/pasted-text
 * variant, since this only ever runs against a stored {@link JobPosting} the candidate clicked on.
 */
@Service
public class VacancyDeviationService {

    private static final Logger log = LoggerFactory.getLogger(VacancyDeviationService.class);

    public static final String PROMPT_KEY = "vacancy_deviation_prompt";

    /** How many of the company's most-recently-applied vacancies are handed to the LLM as comparison context. */
    private static final int MAX_PREVIOUS_VACANCIES = 5;

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final JobPostingManager jobPostingManager;
    private final AppliedVacancyManager appliedVacancyManager;
    private final JsPropertyManager jsPropertyManager;
    private final RateLimiterService rateLimiterService;
    private final DefaultValuesConfig defaultValuesConfig;
    private final VacancyDescriptionRefresher descriptionRefresher;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** Same tradeoff as {@link CvMatchService#lastErrors}: in-memory only, lets the button show *why* a computation failed. */
    private final Map<String, String> lastErrors = new ConcurrentHashMap<>();

    public VacancyDeviationService(JobPostingManager jobPostingManager,
                                    AppliedVacancyManager appliedVacancyManager,
                                    JsPropertyManager jsPropertyManager,
                                    RateLimiterService rateLimiterService,
                                    DefaultValuesConfig defaultValuesConfig,
                                    VacancyDescriptionRefresher descriptionRefresher) {
        this.jobPostingManager = jobPostingManager;
        this.appliedVacancyManager = appliedVacancyManager;
        this.jsPropertyManager = jsPropertyManager;
        this.rateLimiterService = rateLimiterService;
        this.defaultValuesConfig = defaultValuesConfig;
        this.descriptionRefresher = descriptionRefresher;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.VACANCY_DEVIATION, this::runHandler);
    }

    public void enqueue(String jobId) {
        if (rateLimiterService.isQuotaExhausted()) {
            log.info("Vacancy-deviation enqueue skipped for jobId={}: Gemini quota exhausted", jobId);
            return;
        }
        if (rateLimiterService.isJobQueued(jobId, RateLimiterService.RequestType.VACANCY_DEVIATION)) return;
        rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.VACANCY_DEVIATION, jobId,
                Map.of("jobId", jobId, "source", "webapp:VacancyDeviationService#enqueue (per-vacancy deviation-from-CV check)"));
    }

    public boolean isQueued(String jobId) {
        return rateLimiterService.isJobQueued(jobId, RateLimiterService.RequestType.VACANCY_DEVIATION);
    }

    public record QueueItem(String jobId, int position, long etaSeconds) {}

    public List<QueueItem> queueSnapshot() {
        List<QueueItem> result = new ArrayList<>();
        for (RateLimiterService.QueueItem item : rateLimiterService.queueSnapshot()) {
            if (item.type() != RateLimiterService.RequestType.VACANCY_DEVIATION) continue;
            result.add(new QueueItem(item.jobId(), item.position(), item.etaSeconds()));
        }
        return result;
    }

    public String getLastError(String jobId) {
        return lastErrors.get(jobId);
    }

    public void clear(String jobId) {
        rateLimiterService.removeQueued(jobId);
        lastErrors.remove(jobId);
        jobPostingManager.findByJobId(jobId).ifPresent(job -> {
            job.setDeviationScore(null);
            job.setDeviationSummary(null);
            job.setDeviationResultJson(null);
            job.setDeviationComparedTitle(null);
            job.setDeviationComputedAt(null);
            jobPostingManager.save(job);
        });
    }

    private Map<String, Object> runHandler(Map<String, String> payload) throws Exception {
        String jobId = payload.get("jobId");
        try {
            computeAndSave(jobId);
            lastErrors.remove(jobId);
            return Map.of("jobId", jobId);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String message = RateLimiterService.responseBodyOrMessage(cause);
            log.warn("Vacancy-deviation computation failed for jobId={}: {}", jobId, message);
            lastErrors.put(jobId, message);
            throw e;
        }
    }

    private void computeAndSave(String jobId) throws Exception {
        JobPosting job = jobPostingManager.findByJobId(jobId)
                .orElseThrow(() -> new IllegalStateException("Vacancy not found"));

        job = descriptionRefresher.ensureDescription(job);

        String description = job.getDescription();
        if (description == null || description.isBlank()) {
            lastErrors.put(jobId, "No vacancy description available to compare");
            throw new IllegalStateException("No vacancy description available to compare");
        }

        String company = job.getCompany();
        List<AppliedVacancy> previous = company == null || company.isBlank()
                ? List.of() : appliedVacancyManager.findByCompany(company);
        if (previous.isEmpty()) {
            lastErrors.put(jobId, "No previously applied vacancy found for this company");
            throw new IllegalStateException("No previously applied vacancy found for this company");
        }
        if (previous.size() > MAX_PREVIOUS_VACANCIES) {
            previous = previous.subList(0, MAX_PREVIOUS_VACANCIES);
        }

        LLMAbstractEngine engine = rateLimiterService.getEngine();
        if (!engine.isConfigured()) {
            lastErrors.put(jobId, engine.getProviderId() + " is not configured on /llm-config");
            throw new IllegalStateException(engine.getProviderId() + " is not configured on /llm-config");
        }

        String promptTemplate = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultValuesConfig.getVacancyDeviationPrompt());
        String fullPrompt = buildPrompt(job, description, previous, promptTemplate);

        log.info("Vacancy-deviation: computing for jobId={} against {} prior application(s) at '{}' via {}",
                jobId, previous.size(), company, engine.getProviderId());
        LLMAbstractEngine.LlmAnswer answer = engine.submitFromWithModel(fullPrompt, "");

        applyResult(job, fullPrompt, answer.text(), answer.model(), engine.getProviderId().name());
    }

    private String buildPrompt(JobPosting job, String description, List<AppliedVacancy> previous, String promptTemplate) {
        StringBuilder previousBlock = new StringBuilder();
        for (AppliedVacancy p : previous) {
            previousBlock.append("---\nTitle: ").append(p.getTitle() == null ? "" : p.getTitle())
                    .append("\n").append(PromptSafety.wrapUntrusted(p.getDescription() == null ? "" : p.getDescription()))
                    .append("\n");
        }
        return promptTemplate
                + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\nPreviously applied vacancy(ies) at this company:\n" + previousBlock
                + "\nCurrent vacancy:\nTitle: " + job.getTitle()
                + "\n" + PromptSafety.wrapUntrusted(description);
    }

    private void applyResult(JobPosting job, String prompt, String rawText, String model, String provider) {
        job.setDeviationLastPrompt(prompt);
        job.setDeviationLastRawResponse(rawText);
        job.setDeviationLastProvider(provider);
        job.setDeviationLastModel(model);

        String jsonText = rawText == null ? "" : rawText.trim();
        Matcher fence = CODE_FENCE.matcher(jsonText);
        if (fence.find()) jsonText = fence.group(1).trim();

        try {
            JsonNode node = objectMapper.readTree(jsonText);
            Integer score = node.has("matchScoreDelta") && !node.get("matchScoreDelta").isNull()
                    ? clamp(node.get("matchScoreDelta").asInt()) : null;
            String summary = node.has("summary") && !node.get("summary").isNull() ? node.get("summary").asText() : null;
            String comparedTitle = node.has("comparedToTitle") && !node.get("comparedToTitle").isNull()
                    ? node.get("comparedToTitle").asText() : null;

            job.setDeviationScore(score);
            job.setDeviationSummary(summary);
            job.setDeviationComparedTitle(comparedTitle);
            job.setDeviationResultJson(jsonText);
            job.setDeviationComputedAt(java.time.LocalDateTime.now());
            jobPostingManager.save(job);
            log.info("Vacancy-deviation: jobId={} matchScoreDelta={}", job.getJobId(), score);
        } catch (Exception e) {
            log.warn("Vacancy-deviation: could not parse LLM response for jobId={}, storing raw text: {}", job.getJobId(), e.getMessage());
            job.setDeviationScore(null);
            job.setDeviationSummary(null);
            job.setDeviationComparedTitle(null);
            job.setDeviationResultJson(null);
            job.setDeviationComputedAt(java.time.LocalDateTime.now());
            jobPostingManager.save(job);
        }
    }

    private static int clamp(int value) {
        return Math.max(-100, Math.min(100, value));
    }
}
