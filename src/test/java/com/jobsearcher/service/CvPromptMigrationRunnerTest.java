package com.jobsearcher.service;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CvPromptMigrationRunnerTest {

    private JsPropertyManager jsPropertyManager;
    private CvPromptMigrationRunner runner;

    @BeforeEach
    void setUp() {
        jsPropertyManager = mock(JsPropertyManager.class);
        runner = new CvPromptMigrationRunner(jsPropertyManager);
    }

    @Test
    void migratesStalePromptsContainingDoNotDeleteRule() {
        when(jsPropertyManager.findById(CvGenerationService.PROMPT_KEY))
                .thenReturn(Optional.of(new JsProperty(CvGenerationService.PROMPT_KEY,
                        "1. DO NOT DELETE ANYTHING: keep every section, skill...")));
        when(jsPropertyManager.findById(CvGenerationService.BASE_PROMPT_KEY))
                .thenReturn(Optional.of(new JsProperty(CvGenerationService.BASE_PROMPT_KEY,
                        "1. DO NOT DELETE ANYTHING: keep every section...")));
        when(jsPropertyManager.findById(CvGenerationService.PATCH_PROMPT_KEY))
                .thenReturn(Optional.of(new JsProperty(CvGenerationService.PATCH_PROMPT_KEY,
                        "written to be appended after it, not replacing it")));
        when(jsPropertyManager.findById(CvGenerationService.REVIEWER_PROMPT_KEY))
                .thenReturn(Optional.of(new JsProperty(CvGenerationService.REVIEWER_PROMPT_KEY,
                        "3. Formatting / schema issues - legacy prompt without consolidation check")));
        when(jsPropertyManager.findById(CvGenerationService.CLARIFICATION_PROMPT_KEY))
                .thenReturn(Optional.of(new JsProperty(CvGenerationService.CLARIFICATION_PROMPT_KEY,
                        "Ask one entry per genuinely ambiguous, consequential point.")));

        runner.run(new DefaultApplicationArguments(new String[0]));

        verify(jsPropertyManager).deleteById(CvGenerationService.PROMPT_KEY);
        verify(jsPropertyManager).deleteById(CvGenerationService.BASE_PROMPT_KEY);
        verify(jsPropertyManager).deleteById(CvGenerationService.PATCH_PROMPT_KEY);
        verify(jsPropertyManager).deleteById(CvGenerationService.REVIEWER_PROMPT_KEY);
        verify(jsPropertyManager).deleteById(CvGenerationService.CLARIFICATION_PROMPT_KEY);
    }

    @Test
    void preservesUpgradedRoleFocusedPrompts() {
        when(jsPropertyManager.findById(CvGenerationService.PROMPT_KEY))
                .thenReturn(Optional.of(new JsProperty(CvGenerationService.PROMPT_KEY,
                        "1. Role-Focused Consolidation & Prioritization (Source Portfolio Principle)")));
        when(jsPropertyManager.findById(CvGenerationService.REVIEWER_PROMPT_KEY))
                .thenReturn(Optional.of(new JsProperty(CvGenerationService.REVIEWER_PROMPT_KEY,
                        "2. Employer Consolidation - verify that multiple project entries are consolidated.")));

        runner.run(new DefaultApplicationArguments(new String[0]));

        verify(jsPropertyManager, never()).deleteById(CvGenerationService.PROMPT_KEY);
        verify(jsPropertyManager, never()).deleteById(CvGenerationService.REVIEWER_PROMPT_KEY);
    }
}
