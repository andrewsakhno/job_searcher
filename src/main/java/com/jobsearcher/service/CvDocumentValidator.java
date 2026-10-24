package com.jobsearcher.service;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Completeness gate for a {@link CvDocument} before it is rendered/persisted. Jackson happily maps a
 * partial JSON (e.g. {@code {"name": "..."}}) onto the record with null/empty sections, which used to
 * render a blank one-page PDF carrying only the candidate name — this rejects such a document up front.
 */
@Component
public class CvDocumentValidator {

    /** Shortest summary still considered real content rather than a placeholder. */
    static final int MIN_SUMMARY_CHARS = 50;

    static final String INCOMPLETE_MESSAGE = "CvDocument is incomplete: missing required sections (skills, experience, or summary).";

    /** Throws {@link IllegalArgumentException} naming every missing section when {@code doc} lacks real content. */
    public void validateComplete(CvDocument doc) {
        if (doc == null) {
            throw new IllegalArgumentException(INCOMPLETE_MESSAGE + " Document is null.");
        }
        List<String> missing = new ArrayList<>();
        if (isBlank(doc.name())) missing.add("name");
        if (isBlank(doc.summary()) || doc.summary().trim().length() < MIN_SUMMARY_CHARS) {
            missing.add("summary (min " + MIN_SUMMARY_CHARS + " chars)");
        }
        if (!hasSkillGroup(doc.skills())) missing.add("skills");
        if (!hasExperienceWithBullets(doc.experience())) missing.add("experience (with bullets)");
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(INCOMPLETE_MESSAGE + " Missing: " + String.join(", ", missing));
        }
    }

    private boolean hasSkillGroup(List<CvDocument.SkillGroup> skills) {
        return skills != null && skills.stream()
                .anyMatch(g -> g != null && !isBlank(g.items()));
    }

    private boolean hasExperienceWithBullets(List<CvDocument.Experience> experience) {
        return experience != null && experience.stream()
                .anyMatch(e -> e != null && e.bullets() != null && e.bullets().stream().anyMatch(b -> !isBlank(b)));
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
