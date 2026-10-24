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
}
