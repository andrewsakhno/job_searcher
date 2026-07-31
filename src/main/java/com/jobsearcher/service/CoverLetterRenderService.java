package com.jobsearcher.service;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;
import org.jsoup.helper.W3CDom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders a {@link CoverLetterDocument} to HTML (Thymeleaf template {@code cover-letter-generated.html})
 * and on to PDF (openhtmltopdf — pure Java, no browser), the cover-letter sibling of
 * {@link CvRenderService}. The bundled DejaVu Sans fonts (resources/fonts) are embedded in the PDF
 * so Cyrillic and Polish diacritics survive — the PDF built-in fonts cover neither. The ~10 lines
 * of font setup are duplicated from {@link CvRenderService} deliberately, so the two render paths
 * stay independent (a cover letter renders a letter-shaped page, not a CV).
 *
 * <p>Also owns {@link #verifyReadability} — a best-effort, deliberately-permissive check (mirroring
 * {@link CvRenderService#verifyAts}, simplified to the flat {@link CoverLetterDocument} shape) that
 * extracts the text back out of a freshly-rendered PDF (PDFBox {@link PDFTextStripper}) and flags a
 * missing candidate name, a drastically-short extraction, or a large stretch of replacement glyphs.
 */
@Service
public class CoverLetterRenderService {

    private static final Logger log = LoggerFactory.getLogger(CoverLetterRenderService.class);

    private static final String TEMPLATE = "cover-letter-generated";
    private static final String FONT_FAMILY = "DejaVu Sans";

    /** Below this expected-content size the length ratio check is skipped — too small to reason about. */
    private static final int MIN_EXPECTED_CHARS = 200;
    /** Warn when extracted non-space text is under this fraction of the source content (clipping/overlap). */
    private static final double MIN_LENGTH_RATIO = 0.5;
    /** Absolute floor of replacement/undefined chars before the ratio gate even applies (font/glyph loss). */
    private static final int REPLACEMENT_MIN_COUNT = 10;
    /** …and they must also exceed this fraction of the extracted text to count as a "large stretch". */
    private static final double REPLACEMENT_MIN_RATIO = 0.005;

    private final TemplateEngine templateEngine;

    public CoverLetterRenderService(TemplateEngine templateEngine) {
        this.templateEngine = templateEngine;
    }

    public String renderHtml(CoverLetterDocument doc) {
        Context context = new Context();
        context.setVariable("letter", doc);
        return templateEngine.process(TEMPLATE, context);
    }

    public byte[] renderPdf(CoverLetterDocument doc) throws Exception {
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

    /**
     * Best-effort readability check of a freshly-rendered cover-letter PDF. Extracts the text back
     * out and tests three deliberately-loose signals against the {@link CoverLetterDocument} that
     * produced it; returns a human-readable warning (multiple joined with {@code "; "}) or
     * {@code null} when nothing looks wrong — it errs toward silence (a false positive on a fine
     * letter is worse than a false negative). See {@link CvRenderService#verifyAts} for the CV
     * analogue this simplifies.
     */
    public String verifyReadability(CoverLetterDocument doc, byte[] pdfBytes) {
        if (doc == null || pdfBytes == null || pdfBytes.length == 0) return null;
        String extracted;
        try (PDDocument document = PDDocument.load(pdfBytes)) {
            extracted = new PDFTextStripper().getText(document);
        } catch (Exception e) {
            log.warn("Readability check: could not extract text from rendered cover-letter PDF: {}", e.getMessage());
            return "rendered PDF is not machine-readable (" + e.getMessage() + ")";
        }
        if (extracted == null) extracted = "";
        String norm = extracted.toLowerCase().replaceAll("\\s+", " ").trim();
        List<String> warnings = new ArrayList<>();

        // Signal 1 — candidate name survived extraction.
        String name = doc.name();
        if (name != null && !name.isBlank()) {
            List<String> tokens = significantTokens(name);
            long found = tokens.stream().filter(norm::contains).count();
            if (!tokens.isEmpty() && found * 2 < tokens.size()) {
                warnings.add("candidate name not found in extracted PDF text");
            }
        }

        // Signal 2 — extracted text isn't drastically shorter than the source content.
        int expected = nonSpaceLength(contentText(doc));
        int actual = nonSpaceLength(extracted);
        if (expected >= MIN_EXPECTED_CHARS && actual < expected * MIN_LENGTH_RATIO) {
            warnings.add("extracted text far shorter than expected (" + actual + " vs ~" + expected + " chars)");
        }

        // Signal 3 — no large stretch of replacement/undefined glyphs.
        int bad = countReplacementChars(extracted);
        if (bad > REPLACEMENT_MIN_COUNT && !extracted.isEmpty()
                && bad > extracted.length() * REPLACEMENT_MIN_RATIO) {
            warnings.add("many unreadable/replacement characters (" + bad + ") — possible missing font glyphs");
        }

        return warnings.isEmpty() ? null : String.join("; ", warnings);
    }

    /** Letter-only, lowercased name tokens of length ≥ 2 (drops initials/punctuation so one diacritic slip doesn't fail the check). */
    private List<String> significantTokens(String name) {
        List<String> tokens = new ArrayList<>();
        for (String raw : name.trim().split("\\s+")) {
            String t = raw.toLowerCase().replaceAll("[^\\p{L}]", "");
            if (t.length() >= 2) tokens.add(t);
        }
        return tokens;
    }

    /** All meaningful textual content of the letter, concatenated — the baseline the extracted PDF text is sized against. */
    private String contentText(CoverLetterDocument doc) {
        StringBuilder sb = new StringBuilder();
        append(sb, doc.name());
        append(sb, doc.contacts());
        append(sb, doc.date());
        append(sb, doc.greeting());
        if (doc.body() != null) doc.body().forEach(p -> append(sb, p));
        append(sb, doc.closing());
        append(sb, doc.signature());
        return sb.toString();
    }

    private void append(StringBuilder sb, String s) {
        if (s != null && !s.isBlank()) sb.append(s).append(' ');
    }

    private int nonSpaceLength(String s) {
        return s == null ? 0 : s.replaceAll("\\s+", "").length();
    }

    /** Counts {@code U+FFFD} plus non-whitespace ISO control chars — the shapes a lost/undefined glyph extracts as. */
    private int countReplacementChars(String s) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '�' || (Character.isISOControl(c) && c != '\t' && c != '\n' && c != '\r' && c != '\f')) {
                count++;
            }
        }
        return count;
    }

    private InputStream font(String classpathLocation) {
        InputStream in = CoverLetterRenderService.class.getResourceAsStream(classpathLocation);
        if (in == null) {
            throw new IllegalStateException("Bundled font not found on classpath: " + classpathLocation);
        }
        return in;
    }
}
