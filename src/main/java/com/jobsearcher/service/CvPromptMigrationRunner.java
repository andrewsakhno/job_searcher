package com.jobsearcher.service;

import com.jobsearcher.manager.JsPropertyManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.function.Predicate;

/**
 * Startup migration that checks {@code js_properties} for legacy prompt overrides containing the
 * deprecated "DO NOT DELETE ANYTHING" rule or obsolete clarification/reviewer text, and clears
 * them so the upgraded role-focused, consolidated defaults from {@code default-values.yml} take
 * effect immediately without requiring manual database editing or UI resets.
 */
@Component
public class CvPromptMigrationRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CvPromptMigrationRunner.class);

    private final JsPropertyManager jsPropertyManager;

    public CvPromptMigrationRunner(JsPropertyManager jsPropertyManager) {
        this.jsPropertyManager = jsPropertyManager;
    }

    @Override
    public void run(ApplicationArguments args) {
        migrateStalePrompt(CvGenerationService.PROMPT_KEY, "DO NOT DELETE ANYTHING");
        migrateStalePrompt(CvGenerationService.BASE_PROMPT_KEY, "DO NOT DELETE ANYTHING");
        migrateStalePrompt(CvGenerationService.PATCH_PROMPT_KEY, "written to be appended after it, not replacing it");
        migrateStalePrompt(CvGenerationService.REVIEWER_PROMPT_KEY, "Formatting / schema issues",
                val -> !val.contains("Employer Consolidation") && !val.contains("employer consolidation"));
        migrateStalePrompt(CvGenerationService.CLARIFICATION_PROMPT_KEY, "Ask one entry per genuinely ambiguous",
                val -> !val.contains("Adjacent Skills") && !val.contains("SonarQube"));
    }

    private void migrateStalePrompt(String key, String legacySubstring) {
        migrateStalePrompt(key, legacySubstring, val -> true);
    }

    private void migrateStalePrompt(String key, String legacySubstring, Predicate<String> condition) {
        jsPropertyManager.findById(key).ifPresent(prop -> {
            String val = prop.getValue();
            if (val != null && val.contains(legacySubstring) && condition.test(val)) {
                jsPropertyManager.deleteById(key);
                log.info("Migrated stale prompt key '{}' in js_properties (contained legacy rule '{}'). Cleared row to activate upgraded role-focused default from default-values.yml.",
                        key, legacySubstring);
            }
        });
    }
}
