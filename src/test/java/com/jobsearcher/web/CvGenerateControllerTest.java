package com.jobsearcher.web;

import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.GeneratedCvBaseManager;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.manager.ManualCvGenerationManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.service.CvDocumentValidator;
import com.jobsearcher.service.CvGenerationService;
import com.jobsearcher.service.CvRenderService;
import com.jobsearcher.service.RateLimiterService;
import com.jobsearcher.service.VacancyDescriptionRefresher;
import com.jobsearcher.service.VectorMatchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CvGenerateControllerTest {

    private static final String JOB_ID = "job-1";
    private static final String ATTACHED_FILE = "Andrei_Sakhno_CV.pdf";
    private static final byte[] ATTACHED_PDF = "%PDF-1.7 attached cv".getBytes(StandardCharsets.US_ASCII);
    private static final String DIRECT_ATTACH_META =
            "{\"name\":\"ANDREI SAKHNO\",\"file\":\"" + ATTACHED_FILE + "\",\"source\":\"DIRECT_ATTACH\"}";
    /** Legacy metadata written before the "source" marker existed. */
    private static final String LEGACY_DIRECT_ATTACH_META =
            "{\"name\":\"ANDREI SAKHNO\",\"file\":\"" + ATTACHED_FILE + "\"}";

    private GeneratedCvManager generatedCvManager;
    private CvRenderService renderService;
    private CvGenerateController controller;

    @BeforeEach
    void setUp() {
        generatedCvManager = mock(GeneratedCvManager.class);
        renderService = mock(CvRenderService.class);
        CvGenerationService generationService = new CvGenerationService(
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
        controller = new CvGenerateController(generationService, renderService, generatedCvManager,
                mock(KnowledgeBankManager.class), mock(JobPostingManager.class), mock(RateLimiterService.class));
    }

    @Test
    void viewHtmlForDirectAttachWithNullHtmlReturnsEmbedAndKeepsPdf() {
        GeneratedCv cv = storedCv(DIRECT_ATTACH_META, CvGenerationService.DIRECT_ATTACH_SOURCE);

        ResponseEntity<String> response = controller.viewHtml(JOB_ID);

        assertEmbedServed(response);
        verify(generatedCvManager).updateHtml(eq(JOB_ID), contains("<embed"));
        verify(generatedCvManager, never()).updateRendered(anyString(), any(), any(), any());
        verify(generatedCvManager, never()).updateRenderedUnusable(anyString(), any(), any(), any());
        verifyNoInteractions(renderService);
        assertThat(cv.getPdfBytes()).isEqualTo(ATTACHED_PDF);
    }

    @Test
    void viewHtmlRecognizesLegacyDirectAttachByFileKey() {
        storedCv(LEGACY_DIRECT_ATTACH_META, "MCP_EXTERNAL");

        ResponseEntity<String> response = controller.viewHtml(JOB_ID);

        assertEmbedServed(response);
        verify(generatedCvManager, never()).updateRendered(anyString(), any(), any(), any());
        verifyNoInteractions(renderService);
    }

    @Test
    void downloadPdfForDirectAttachWithoutBytesIsNotFoundAndNeverRenders() {
        GeneratedCv cv = storedCv(DIRECT_ATTACH_META, CvGenerationService.DIRECT_ATTACH_SOURCE);
        cv.setPdfBytes(null);

        ResponseEntity<byte[]> response = controller.downloadPdf(JOB_ID);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(generatedCvManager, never()).updateRendered(anyString(), any(), any(), any());
        verifyNoInteractions(renderService);
    }

    private GeneratedCv storedCv(String contentJson, String provider) {
        GeneratedCv cv = new GeneratedCv(JOB_ID, "English", contentJson, provider);
        cv.setPdfBytes(ATTACHED_PDF);
        when(generatedCvManager.findByJobId(JOB_ID)).thenReturn(Optional.of(cv));
        return cv;
    }

    private static void assertEmbedServed(ResponseEntity<String> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody())
                .contains("<embed")
                .contains("/cv-generate/pdf?jobId=" + JOB_ID)
                .contains(ATTACHED_FILE);
    }
}
