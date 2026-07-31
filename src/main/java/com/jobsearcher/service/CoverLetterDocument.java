package com.jobsearcher.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Structured content of a vacancy-tailored cover letter — exactly the JSON schema the LLM is
 * instructed to return (see {@code cover_letter_generate_prompt} in {@code default-values.yml}),
 * and the model the {@code cover-letter-generated.html} template renders. A cover letter is
 * fundamentally a heading (candidate name/contacts, optional date), a greeting, a few body
 * paragraphs and a sign-off, so this record stays deliberately flat — none of {@link CvDocument}'s
 * skill-group/experience-list structure applies here. Layout (HTML/CSS) is owned by the template;
 * the LLM only produces this content. {@code vacancyTitle} is not rendered — it exists so the
 * manual-generation flow (no stored {@link com.jobsearcher.model.JobPosting} to read a title from)
 * can name its downloaded PDF the same way as the per-vacancy flow, mirroring {@link CvDocument}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CoverLetterDocument(
        String name,
        String contacts,
        String date,
        String greeting,
        List<String> body,
        String closing,
        String signature,
        @JsonProperty("vacancy_title") String vacancyTitle
) {}
