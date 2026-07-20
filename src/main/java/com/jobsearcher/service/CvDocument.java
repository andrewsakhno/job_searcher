package com.jobsearcher.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Structured content of a vacancy-tailored CV — exactly the JSON schema the LLM is instructed to
 * return in {@link CvGenerationService#DEFAULT_PROMPT} (or the user-edited {@code cv_generate_prompt}),
 * and the model the {@code cv-generated.html} template renders. Layout (HTML/CSS) is owned by the
 * template; the LLM only produces this content. {@code experienceAndRoles}, {@code Experience.customer}
 * and {@code vacancyTitle} are optional — populated only when the active prompt's schema asks for them.
 * {@code vacancyTitle} is not rendered by the template; it exists so the manual-generation flow (no
 * stored {@link com.jobsearcher.model.JobPosting} to read a title from) can name its downloaded PDF
 * the same way as the per-vacancy flow, see {@code CvGenerateController#downloadManualPdf}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CvDocument(
        String name,
        String title,
        String contacts,
        String summary,
        @JsonProperty("experience_and_roles") List<String> experienceAndRoles,
        List<SkillGroup> skills,
        List<Experience> experience,
        List<String> education,
        @JsonProperty("vacancy_title") String vacancyTitle
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SkillGroup(String category, String items) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Experience(String period, String company, String customer, String role, List<String> bullets, String tools) {}
}
