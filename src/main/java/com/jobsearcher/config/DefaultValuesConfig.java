package com.jobsearcher.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.util.Map;

/**
 * Loads {@code default-values.yml} — the "factory reset" text for every user-editable prompt in the
 * app, each of which is edited on {@code /profile} or {@code /cv} and persisted to
 * {@code js_properties} under the same key name. Backs the "Сбросить к дефолту" buttons on those
 * fields (each field's {@code GET /api/.../default} endpoint returns the value from here, never the
 * saved one). Keys backed:
 * <ul>
 *   <li>{@code candidate_profile_text} — the {@code /profile} master CV</li>
 *   <li>{@code cv_generate_prompt} — the CV-generation prompt</li>
 *   <li>{@code cover_letter_generate_prompt} — the cover-letter-generation prompt</li>
 *   <li>{@code cv_match_prompt} — the CV-match scoring prompt</li>
 *   <li>{@code cv_match_manual_prompt} — the manual "Check skills" (pasted-text) CV-match scoring prompt</li>
 *   <li>{@code vacancy_deviation_prompt} — the "deviation score" prompt comparing a vacancy against the candidate's prior application(s) at the same company</li>
 *   <li>{@code cv_generate_reviewer_prompt} — the optional CV drafter/reviewer second-pass prompt</li>
 *   <li>{@code cv_generate_clarification_prompt} — the CV-generation "I can't map this skill" clarification contract</li>
 *   <li>{@code cv_generate_base_prompt} — the optimized base+patch CV-generation path's vacancy-neutral base-document prompt (opt-in via {@code cv_generate_optimized_enabled})</li>
 *   <li>{@code cv_generate_patch_prompt} — the optimized base+patch CV-generation path's per-vacancy patch prompt</li>
 *   <li>{@code kb_dialogue_prompt} — the Knowledge Bank AI assistant's dialogue prompt</li>
 *   <li>{@code kb_quiz_prompt} — the Knowledge Bank AI assistant's post-training reinforcement-quiz prompt (Android {@code LEARNT} queue only)</li>
 *   <li>{@code email_classify_prompt} — the applications-inbox email classification prompt</li>
 *   <li>{@code kb_combine_prompt} — the Knowledge Bank "Combine" merge prompt</li>
 *   <li>{@code linkedin_chat_reply_prompt} — the Chrome extension's LinkedIn chat reply-drafting prompt</li>
 *   <li>{@code browser_agent_prompt} — the Chrome extension's goal-directed Browser Agent next-action-decision prompt</li>
 *   <li>{@code facebook_post_summary_prompt} — the FB Groups "summarize" 3-6 word post gist prompt</li>
 *   <li>{@code facebook_post_relevance_prompt} — the FB Groups "analyze relevance" 0-100 needed-score prompt</li>
 *   <li>{@code candidate_skill_extraction_prompt} — the {@code /profile} Skills tab's "Import from Master CV" extraction prompt</li>
 * </ul>
 */
@Component
public class DefaultValuesConfig {

    private static final Logger log = LoggerFactory.getLogger(DefaultValuesConfig.class);

    private String candidateProfileText = "";
    private String cvGeneratePrompt = "";
    private String coverLetterGeneratePrompt = "";
    private String cvMatchPrompt = "";
    private String cvMatchManualPrompt = "";
    private String vacancyDeviationPrompt = "";
    private String cvGenerateReviewerPrompt = "";
    private String cvGenerateClarificationPrompt = "";
    private String cvGenerateBasePrompt = "";
    private String cvGeneratePatchPrompt = "";
    private String kbDialoguePrompt = "";
    private String kbQuizPrompt = "";
    private String emailClassifyPrompt = "";
    private String kbCombinePrompt = "";
    private String linkedinChatReplyPrompt = "";
    private String browserAgentPrompt = "";
    private String facebookPostSummaryPrompt = "";
    private String facebookPostRelevancePrompt = "";
    private String candidateSkillExtractionPrompt = "";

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
                coverLetterGeneratePrompt = String.valueOf(data.getOrDefault("cover_letter_generate_prompt", ""));
                cvMatchPrompt = String.valueOf(data.getOrDefault("cv_match_prompt", ""));
                cvMatchManualPrompt = String.valueOf(data.getOrDefault("cv_match_manual_prompt", ""));
                vacancyDeviationPrompt = String.valueOf(data.getOrDefault("vacancy_deviation_prompt", ""));
                cvGenerateReviewerPrompt = String.valueOf(data.getOrDefault("cv_generate_reviewer_prompt", ""));
                cvGenerateClarificationPrompt = String.valueOf(data.getOrDefault("cv_generate_clarification_prompt", ""));
                cvGenerateBasePrompt = String.valueOf(data.getOrDefault("cv_generate_base_prompt", ""));
                cvGeneratePatchPrompt = String.valueOf(data.getOrDefault("cv_generate_patch_prompt", ""));
                kbDialoguePrompt = String.valueOf(data.getOrDefault("kb_dialogue_prompt", ""));
                kbQuizPrompt = String.valueOf(data.getOrDefault("kb_quiz_prompt", ""));
                emailClassifyPrompt = String.valueOf(data.getOrDefault("email_classify_prompt", ""));
                kbCombinePrompt = String.valueOf(data.getOrDefault("kb_combine_prompt", ""));
                linkedinChatReplyPrompt = String.valueOf(data.getOrDefault("linkedin_chat_reply_prompt", ""));
                browserAgentPrompt = String.valueOf(data.getOrDefault("browser_agent_prompt", ""));
                facebookPostSummaryPrompt = String.valueOf(data.getOrDefault("facebook_post_summary_prompt", ""));
                facebookPostRelevancePrompt = String.valueOf(data.getOrDefault("facebook_post_relevance_prompt", ""));
                candidateSkillExtractionPrompt = String.valueOf(data.getOrDefault("candidate_skill_extraction_prompt", ""));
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

    public String getCoverLetterGeneratePrompt() {
        return coverLetterGeneratePrompt;
    }

    public String getCvMatchPrompt() {
        return cvMatchPrompt;
    }

    public String getCvMatchManualPrompt() {
        return cvMatchManualPrompt;
    }

    public String getVacancyDeviationPrompt() {
        return vacancyDeviationPrompt;
    }

    public String getCvGenerateReviewerPrompt() {
        return cvGenerateReviewerPrompt;
    }

    public String getCvGenerateClarificationPrompt() {
        return cvGenerateClarificationPrompt;
    }

    public String getCvGenerateBasePrompt() {
        return cvGenerateBasePrompt;
    }

    public String getCvGeneratePatchPrompt() {
        return cvGeneratePatchPrompt;
    }

    public String getKbDialoguePrompt() {
        return kbDialoguePrompt;
    }

    public String getKbQuizPrompt() {
        return kbQuizPrompt;
    }

    public String getEmailClassifyPrompt() {
        return emailClassifyPrompt;
    }

    public String getKbCombinePrompt() {
        return kbCombinePrompt;
    }

    public String getLinkedinChatReplyPrompt() {
        return linkedinChatReplyPrompt;
    }

    public String getBrowserAgentPrompt() {
        return browserAgentPrompt;
    }

    public String getFacebookPostSummaryPrompt() {
        return facebookPostSummaryPrompt;
    }

    public String getFacebookPostRelevancePrompt() {
        return facebookPostRelevancePrompt;
    }

    public String getCandidateSkillExtractionPrompt() {
        return candidateSkillExtractionPrompt;
    }
}
