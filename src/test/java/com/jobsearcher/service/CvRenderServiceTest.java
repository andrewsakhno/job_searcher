package com.jobsearcher.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CvRenderServiceTest {

    private final CvRenderService renderService = CvTestDocuments.renderService();

    @Test
    void completeDocumentPassesAtsCheck() throws Exception {
        CvDocument doc = CvTestDocuments.complete();

        CvRenderService.AtsResult result = renderService.verifyAts(doc, renderService.renderPdf(doc));

        assertThat(result.blank()).isFalse();
        assertThat(result.warning()).isNull();
    }

    @Test
    void nameOnlyDocumentIsFlaggedAsBlankRender() throws Exception {
        CvDocument doc = CvTestDocuments.nameOnly();

        CvRenderService.AtsResult result = renderService.verifyAts(doc, renderService.renderPdf(doc));

        assertThat(result.blank()).isTrue();
        assertThat(result.warning()).isEqualTo(CvRenderService.BLANK_RENDER_WARNING);
    }

    @Test
    void unparseablePdfIsFlaggedAsBlankRender() {
        CvRenderService.AtsResult result = renderService.verifyAts(CvTestDocuments.complete(), new byte[]{1, 2, 3});

        assertThat(result.blank()).isTrue();
    }
}
