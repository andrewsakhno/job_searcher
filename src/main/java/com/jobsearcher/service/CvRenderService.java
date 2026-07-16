package com.jobsearcher.service;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.jsoup.Jsoup;
import org.jsoup.helper.W3CDom;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Renders a {@link CvDocument} to HTML (Thymeleaf template {@code cv-generated.html}) and on to
 * PDF (openhtmltopdf — pure Java, no browser). Both are produced on demand from the stored JSON;
 * nothing rendered is persisted. The bundled DejaVu Sans fonts (resources/fonts) are embedded in
 * the PDF so Cyrillic and Polish diacritics survive — the PDF built-in fonts cover neither.
 */
@Service
public class CvRenderService {

    private static final String TEMPLATE = "cv-generated";
    private static final String FONT_FAMILY = "DejaVu Sans";

    private final TemplateEngine templateEngine;

    public CvRenderService(TemplateEngine templateEngine) {
        this.templateEngine = templateEngine;
    }

    public String renderHtml(CvDocument doc) {
        Context context = new Context();
        context.setVariable("cv", doc);
        return templateEngine.process(TEMPLATE, context);
    }

    public byte[] renderPdf(CvDocument doc) throws Exception {
        String html = renderHtml(doc);
        // openhtmltopdf needs well-formed XML; jsoup's W3CDom normalizes the HTML5 output safely.
        org.w3c.dom.Document w3cDoc = new W3CDom().fromJsoup(Jsoup.parse(html));
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFastMode();
            builder.useFont(() -> font("/fonts/DejaVuSans.ttf"), FONT_FAMILY, 400,
                    BaseRendererBuilder.FontStyle.NORMAL, true);
            builder.useFont(() -> font("/fonts/DejaVuSans-Bold.ttf"), FONT_FAMILY, 700,
                    BaseRendererBuilder.FontStyle.NORMAL, true);
            builder.withW3cDocument(w3cDoc, null);
            builder.toStream(out);
            builder.run();
            return out.toByteArray();
        }
    }

    private InputStream font(String classpathLocation) {
        InputStream in = CvRenderService.class.getResourceAsStream(classpathLocation);
        if (in == null) {
            throw new IllegalStateException("Bundled font not found on classpath: " + classpathLocation);
        }
        return in;
    }
}
