package com.jobsearcher.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * The small, vacancy-specific delta the "patch" LLM call returns in
 * {@code CvGenerationService}'s optimized generation path — everything that actually differs from
 * one vacancy to the next, applied on top of the cached, vacancy-neutral base
 * {@link CvDocument} ({@link GeneratedCvBase}) instead of the model re-emitting the whole document.
 * Every field is optional/nullable: the model omits whatever doesn't apply to this vacancy.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CvPatch(
        @JsonProperty("vacancy_title") String vacancyTitle,
        @JsonProperty("tailored_title") String tailoredTitle,
        @JsonProperty("tailored_summary") String tailoredSummary,
        @JsonProperty("summary_addition") String summaryAddition,
        @JsonProperty("roles_addition") String rolesAddition,
        @JsonProperty("skills_additions") List<SkillAddition> skillsAdditions,
        @JsonProperty("requirement_bullets") List<RequirementBullet> requirementBullets,
        @JsonProperty("consolidated_experience") List<CvDocument.Experience> consolidatedExperience
) {
    /** Backward-compatible constructor for existing tests and callers without tailored title/summary/experience. */
    public CvPatch(String vacancyTitle, String summaryAddition, String rolesAddition,
                   List<SkillAddition> skillsAdditions, List<RequirementBullet> requirementBullets) {
        this(vacancyTitle, null, null, summaryAddition, rolesAddition, skillsAdditions, requirementBullets, null);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SkillAddition(String category, String items) {}

    /** {@code hint} identifies which base experience entry this bullet belongs to (matched against company/role/customer text); a blank/unmatched hint falls back to "experience_and_roles". */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RequirementBullet(String hint, String bullet) {}
}
