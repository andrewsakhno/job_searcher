package com.jobsearcher.service;

import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.GeneratedCvBaseManager;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.manager.ManualCvGenerationManager;
import com.jobsearcher.manager.ModelOverrideManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class CvGenerationServiceTest {

    private static final String JOB_ID = "job-1";

    private GeneratedCvManager generatedCvManager;
    private CvRenderService renderService;
    private CvGenerationService service;

    @BeforeEach
    void setUp() {
        generatedCvManager = mock(GeneratedCvManager.class);
        renderService = CvTestDocuments.renderService();
        service = new CvGenerationService(
                mock(RateLimiterService.class),
                mock(JobPostingManager.class),
                mock(JsPropertyManager.class),
                mock(ModelOverrideManager.class),
                generatedCvManager,
                mock(ManualCvGenerationManager.class),
                mock(KnowledgeBankManager.class),
                mock(GeneratedCvBaseManager.class),
                renderService,
                mock(DefaultValuesConfig.class),
                mock(VacancyDescriptionRefresher.class),
                mock(VectorMatchService.class),
                new CvDocumentValidator());
    }

    @Test
    void attachingPartialJsonIsRejectedBeforePersisting() {
        String partialJson = "{\"name\":\"Andrei Sakhno\",\"file\":\"cv.pdf\"}";

        assertThatThrownBy(() -> service.attachCv(JOB_ID, null, partialJson, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CvDocument is incomplete")
                .hasMessageContaining("skills")
                .hasMessageContaining("experience");
        verify(generatedCvManager, never()).upsert(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void renderingDocumentWithEmptySectionsFailsValidation() {
        assertThatThrownBy(() -> service.renderAndStore(JOB_ID, CvTestDocuments.nameOnly()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CvDocument is incomplete");
        verify(generatedCvManager, never()).updateRendered(anyString(), any(), any(), any());
    }

    @Test
    void completeDocumentIsStoredAsWorkingCv() {
        service.renderAndStore(JOB_ID, CvTestDocuments.complete());

        verify(generatedCvManager).updateRendered(eq(JOB_ID), anyString(), any(byte[].class), eq(null));
        verify(generatedCvManager, never()).updateRenderedUnusable(anyString(), any(), any(), any());
    }

    @Test
    void attachingNonPdfBytesIsRejected() {
        byte[] notPdf = "hello".getBytes(StandardCharsets.US_ASCII);

        assertThatThrownBy(() -> service.attachPdf(JOB_ID, notPdf, "cv.pdf", "Andrei Sakhno", null))
                .isInstanceOf(IllegalArgumentException.class);
        verify(generatedCvManager, never()).upsert(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void attachingBlankPdfIsRejected() throws Exception {
        byte[] blankPdf = renderService.renderPdf(CvTestDocuments.nameOnly());

        assertThatThrownBy(() -> service.attachPdf(JOB_ID, blankPdf, "cv.pdf", "Andrei Sakhno", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Attached PDF rejected");
        verify(generatedCvManager, never()).upsert(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void mergeBaseAndPatchAppliesTailoredTitleAndSummaryAndConsolidatedExperience() {
        CvDocument base = new CvDocument(
                "Andrei Sakhno",
                "Senior Java Developer",
                "Krakow | a.sakhno2@gmail.com",
                "Base developer summary with broad experience across multiple domains.",
                List.of("Microservices architecture"),
                List.of(new CvDocument.SkillGroup("Languages", "Java, Kotlin")),
                List.of(
                        new CvDocument.Experience("2026 - Present", "Personal Projects", null, "Indie Dev", List.of("Telemetry"), "Kotlin"),
                        new CvDocument.Experience("2016 - 2026", "EPAM Systems", "LSEG", "Key Developer", List.of("Microservices"), "Java")
                ),
                List.of("B.S. Automation Engineering"),
                "Java Engineer"
        );

        List<CvDocument.Experience> consolidated = List.of(
                new CvDocument.Experience(
                        "2016 - 2026",
                        "EPAM Systems",
                        "London Stock Exchange Group (LSEG), Ford Automotive, Chubb",
                        "Technical Delivery Manager / Software Security Lead",
                        List.of("Led cross-functional teams of 13 engineers delivering Zero Trust microservices"),
                        "Java 21, Spring Boot, GKE, SonarQube, OAuth2"
                )
        );

        CvPatch patch = new CvPatch(
                "Technical Delivery Manager (DevSecOps)",
                "TECHNICAL DELIVERY MANAGER (DEVSECOPS) / SOFTWARE SECURITY LEAD",
                "Hands-on Technical Delivery Manager and DevSecOps Lead with 15+ years enterprise banking experience.",
                "Ignored addition when tailored_summary is set",
                "DevSecOps Release Governance",
                List.of(new CvPatch.SkillAddition("Security", "SonarQube, Snyk, Vault")),
                List.of(new CvPatch.RequirementBullet("EPAM", "Integrated automated SAST/DAST checks into CI/CD pipelines")),
                consolidated
        );

        CvDocument merged = service.mergeBaseAndPatch(base, patch);

        assertThat(merged.title()).isEqualTo("TECHNICAL DELIVERY MANAGER (DEVSECOPS) / SOFTWARE SECURITY LEAD");
        assertThat(merged.summary()).isEqualTo("Hands-on Technical Delivery Manager and DevSecOps Lead with 15+ years enterprise banking experience.");
        assertThat(merged.experienceAndRoles()).contains("DevSecOps Release Governance");
        assertThat(merged.vacancyTitle()).isEqualTo("Technical Delivery Manager (DevSecOps)");
        assertThat(merged.experience()).hasSize(1);
        CvDocument.Experience epam = merged.experience().get(0);
        assertThat(epam.company()).isEqualTo("EPAM Systems");
        assertThat(epam.role()).isEqualTo("Technical Delivery Manager / Software Security Lead");
        assertThat(epam.bullets()).contains(
                "Led cross-functional teams of 13 engineers delivering Zero Trust microservices",
                "Integrated automated SAST/DAST checks into CI/CD pipelines"
        );
    }

    @Test
    void mergeBaseAndPatchBackwardCompatibleWhenTailoredFieldsNull() {
        CvDocument base = new CvDocument(
                "Andrei Sakhno",
                "Senior Java Developer",
                "Krakow",
                "Base developer summary.",
                List.of(),
                List.of(),
                List.of(new CvDocument.Experience("2016 - 2026", "EPAM Systems", null, "Developer", List.of("Dev"), "Java")),
                List.of("B.S. Automation Engineering"),
                "Base Title"
        );

        CvPatch legacyPatch = new CvPatch(
                "Vacancy Title",
                "Appended summary sentence.",
                null,
                null,
                null
        );

        CvDocument merged = service.mergeBaseAndPatch(base, legacyPatch);

        assertThat(merged.title()).isEqualTo("Senior Java Developer");
        assertThat(merged.summary()).isEqualTo("Base developer summary. Appended summary sentence.");
        assertThat(merged.experience()).hasSize(1);
    }
}
