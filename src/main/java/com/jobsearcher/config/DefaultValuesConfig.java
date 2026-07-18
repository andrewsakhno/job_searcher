package com.jobsearcher.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.util.Map;

/**
 * Loads {@code default-values.yml} — the "factory reset" text for the {@code /profile} master CV
 * (`candidate_profile_text`) and the CV-generation prompt (`cv_generate_prompt`), each editable
 * on {@code /profile} and persisted to {@code js_properties}. Backs the "Сбросить к дефолту"
 * buttons on those fields ({@code GET /api/profile/default}, {@code GET /api/cv-generate-settings/default}).
 */
@Component
public class DefaultValuesConfig {

    private static final Logger log = LoggerFactory.getLogger(DefaultValuesConfig.class);

    private String candidateProfileText = "";
    private String cvGeneratePrompt = "";

    public DefaultValuesConfig(@Value("classpath:default-values.yml") Resource resource) {
        try {
            if (!resource.exists()) {
                log.warn("default-values.yml not found, default candidate profile / CV-generate prompt will be empty");
                return;
            }
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(resource.getInputStream());
            if (data != null) {
                candidateProfileText = String.valueOf(data.getOrDefault("candidate_profile_text", ""));
                cvGeneratePrompt = String.valueOf(data.getOrDefault("cv_generate_prompt", ""));
            }
        } catch (Exception e) {
            log.error("Error loading default-values.yml", e);
        }
    }

    public String getCandidateProfileText() {
        return candidateProfileText;
    }

    public String getCvGeneratePrompt() {
        return cvGeneratePrompt;
    }
}
