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
 * Renders a {@link CvDocument} to HTML (Thymeleaf template {@code cv-generated.html}) and on to
 * PDF (openhtmltopdf — pure Java, no browser). Both are produced on demand from the stored JSON;
 * nothing rendered is persisted. The bundled DejaVu Sans fonts (resources/fonts) are embedded in
 * the PDF so Cyrillic and Polish diacritics survive — the PDF built-in fonts cover neither.
 *
 * <p>Also owns {@link #verifyAts} — a best-effort ATS-readability sanity check that extracts the
 * text back out of a freshly-rendered PDF (PDFBox, the same {@link PDFTextStripper} the
 * {@code /profile} import uses) and looks for signs the layout silently produced a PDF that looks
 * fine as an image but extracts as garbled/incomplete text (overlap, clipping, a missing glyph
 * turning into replacement boxes). Deliberately permissive — a false positive (flagging a fine CV)
 * is worse than a false negative here.
 */
@Service
public class CvRenderService {

    private static final Logger log = LoggerFactory.getLogger(CvRenderService.class);

    private static final String TEMPLATE = "cv-generated";
    private static final String FONT_FAMILY = "DejaVu Sans";

    /** Below this expected-content size the length ratio check is skipped — too small to reason about. */
    private static final int MIN_EXPECTED_CHARS = 200;
    /** Absolute floor of extracted non-space text: anything shorter is a blank/corrupt render regardless of the source. */
    static final int MIN_EXTRACTED_CHARS = 150;
    static final String BLANK_RENDER_WARNING =
            "Extracted text too short (< " + MIN_EXTRACTED_CHARS + " chars); probable empty or corrupt document rendering";
    /** Warn when extracted non-space text is under this fraction of the source content (clipping/overlap). */
    private static final double MIN_LENGTH_RATIO = 0.5;
    /** Absolute floor of replacement/undefined chars before the ratio gate even applies (font/glyph loss). */
    private static final int REPLACEMENT_MIN_COUNT = 10;
    /** …and they must also exceed this fraction of the extracted text to count as a "large stretch". */
    private static final double REPLACEMENT_MIN_RATIO = 0.005;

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

    /**
     * Best-effort ATS-readability check of a freshly-rendered CV PDF. Extracts the text back out
     * (PDFBox {@link PDFTextStripper}) and tests three signals against the {@link CvDocument} that
     * produced it; returns an {@link AtsResult} whose human-readable warning (multiple joined with
     * {@code "; "}) is {@code null} when nothing looks wrong. Thresholds are intentionally loose — this is a passive
     * quality signal, so it errs toward staying silent rather than crying wolf on a fine CV:
     * <ul>
     *   <li><b>Blank floor</b> — fewer than {@value #MIN_EXTRACTED_CHARS} non-space chars extracted
     *       (or a missing/unparseable PDF) short-circuits as a {@link AtsResult#blank()} result.</li>
     *   <li><b>Name presence</b> — fewer than half of the candidate name's significant tokens
     *       survive in the extracted text (a strong sign the header rendered as unselectable
     *       image-like glyphs or got pushed off-page).</li>
     *   <li><b>Extraction length</b> — the extracted non-space text is under {@value #MIN_LENGTH_RATIO}
     *       of the source content's non-space length (content clipped/overlapped away), only when
     *       the source is at least {@value #MIN_EXPECTED_CHARS} chars to begin with.</li>
     *   <li><b>Glyph loss</b> — a large stretch of replacement ({@code U+FFFD}) or undefined control
     *       characters (a missing font glyph, which matters for the Cyrillic/Polish CVs DejaVu Sans
     *       is embedded for): more than {@value #REPLACEMENT_MIN_COUNT} such chars <i>and</i> over
     *       {@value #REPLACEMENT_MIN_RATIO} of the extracted text.</li>
     * </ul>
     * A PDF that cannot even be re-opened/parsed is itself reported as unreadable.
     */
    public AtsResult verifyAts(CvDocument doc, byte[] pdfBytes) {
        if (pdfBytes == null || pdfBytes.length == 0) return AtsResult.blank(BLANK_RENDER_WARNING);
        if (doc == null) return AtsResult.PASSED;
        String extracted;
        try (PDDocument document = PDDocument.load(pdfBytes)) {
            extracted = new PDFTextStripper().getText(document);
        } catch (Exception e) {
            log.warn("ATS check: could not extract text from rendered PDF: {}", e.getMessage());
            return AtsResult.blank("rendered PDF is not machine-readable (" + e.getMessage() + ")");
        }
        if (extracted == null) extracted = "";
        // Signal 0 — sanity floor: a near-empty PDF is unusable no matter how small the source was.
        if (nonSpaceLength(extracted) < MIN_EXTRACTED_CHARS) {
            return AtsResult.blank(BLANK_RENDER_WARNING);
        }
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

        return warnings.isEmpty() ? AtsResult.PASSED : AtsResult.warning(String.join("; ", warnings));
    }

    /**
     * Outcome of {@link #verifyAts}: {@code warning} is null when nothing looks wrong; {@code blank}
     * marks a PDF that is empty/unreadable and must never be stored as a working ({@code OK}) CV.
     */
    public record AtsResult(String warning, boolean blank) {
        public static final AtsResult PASSED = new AtsResult(null, false);

        static AtsResult warning(String warning) {
            return new AtsResult(warning, false);
        }

        static AtsResult blank(String warning) {
            return new AtsResult(warning, true);
        }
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

    /** All meaningful textual content of the document, concatenated — the baseline the extracted PDF text is sized against. */
    private String contentText(CvDocument doc) {
        StringBuilder sb = new StringBuilder();
        append(sb, doc.name());
        append(sb, doc.title());
        append(sb, doc.contacts());
        append(sb, doc.summary());
        if (doc.experienceAndRoles() != null) doc.experienceAndRoles().forEach(s -> append(sb, s));
        if (doc.skills() != null) doc.skills().forEach(g -> { append(sb, g.category()); append(sb, g.items()); });
        if (doc.experience() != null) doc.experience().forEach(e -> {
            append(sb, e.period()); append(sb, e.company()); append(sb, e.customer());
            append(sb, e.role()); append(sb, e.tools());
            if (e.bullets() != null) e.bullets().forEach(b -> append(sb, b));
        });
        if (doc.education() != null) doc.education().forEach(s -> append(sb, s));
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
        InputStream in = CvRenderService.class.getResourceAsStream(classpathLocation);
        if (in == null) {
            throw new IllegalStateException("Bundled font not found on classpath: " + classpathLocation);
        }
        return in;
    }
}
