package com.jobsearcher.manager;

import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.repository.GeneratedCvRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

@Component
public class GeneratedCvManager {

    public static final String STATUS_OK = "OK";
    public static final String STATUS_ERROR = "ERROR";
    public static final String STATUS_NEEDS_INPUT = "NEEDS_INPUT";

    private final GeneratedCvRepository repository;

    public GeneratedCvManager(GeneratedCvRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<GeneratedCv> findByJobId(String jobId) {
        return repository.findByJobId(jobId);
    }

    @Transactional(readOnly = true)
    public Optional<GeneratedCv> findLatestWorking() {
        return repository.findAll().stream()
                .filter(c -> isOk(c.getStatus()) && c.getPdfBytes() != null && c.getPdfBytes().length > 0)
                .max((a, b) -> {
                    if (a.getUpdatedAt() == null && b.getUpdatedAt() == null) return 0;
                    if (a.getUpdatedAt() == null) return -1;
                    if (b.getUpdatedAt() == null) return 1;
                    return a.getUpdatedAt().compareTo(b.getUpdatedAt());
                });
    }

    /**
     * Inserts or overwrites the single generated CV for {@code jobId}. Any previously stored
     * rendered HTML/PDF is cleared — it belongs to the old JSON; the caller re-renders and stores
     * the new pair via {@link #updateRendered}.
     */
    @Transactional
    public GeneratedCv upsert(String jobId, String language, String contentJson, String provider) {
        GeneratedCv cv = repository.findByJobId(jobId)
                .map(existing -> {
                    existing.setLanguage(language);
                    existing.setContentJson(contentJson);
                    existing.setProvider(provider);
                    existing.setStatus(STATUS_OK);
                    existing.setHtmlText(null);
                    existing.setPdfBytes(null);
                    existing.setAtsWarning(null);
                    existing.setUpdatedAt(LocalDateTime.now());
                    return existing;
                })
                .orElseGet(() -> new GeneratedCv(jobId, language, contentJson, provider));
        return repository.save(cv);
    }

    /**
     * Records a generation failure as an ERROR row (no PDF, {@code errorHtml} served in place of a
     * real CV) — but never clobbers a <em>working</em> CV: it writes only when the vacancy has no
     * {@code generated_cvs} row yet or the existing row's status is not {@code OK} (NULL counts as
     * {@code OK}). A working CV/PDF is thus never lost to a later failure (regeneration replaces it
     * only on its own success, see {@link #upsert}), while a prior {@code NEEDS_INPUT} (or earlier
     * {@code ERROR}) row is freely overwritten by a fresh failure — the two non-OK terminal states
     * overwrite each other, symmetric with {@link #markNeedsInput}.
     */
    @Transactional
    public void markErrorIfAbsent(String jobId, String language, String provider, String errorHtml) {
        Optional<GeneratedCv> existing = repository.findByJobId(jobId);
        if (existing.isPresent() && isOk(existing.get().getStatus())) return;
        GeneratedCv cv = existing.orElseGet(() -> new GeneratedCv(jobId, language, null, provider));
        cv.setLanguage(language);
        cv.setProvider(provider);
        cv.setStatus(STATUS_ERROR);
        cv.setContentJson(null);
        cv.setHtmlText(errorHtml);
        cv.setPdfBytes(null);
        cv.setAtsWarning(null);
        cv.setPendingClarifications(null);
        cv.setUpdatedAt(LocalDateTime.now());
        repository.save(cv);
    }

    /**
     * Records a "needs candidate input" row (status {@code NEEDS_INPUT}, no CV content — the LLM asked
     * clarifying questions carried in {@code pendingClarificationsJson}). Same never-clobber-a-working-CV
     * rule as {@link #markErrorIfAbsent}: writes only when the vacancy has no row yet or the existing
     * row's status is not {@code OK} (NULL counts as {@code OK}) — so a working CV is preserved, but a
     * prior {@code ERROR}/{@code NEEDS_INPUT} row is overwritten by this fresh request for input.
     */
    @Transactional
    public void markNeedsInput(String jobId, String language, String provider, String pendingClarificationsJson) {
        Optional<GeneratedCv> existing = repository.findByJobId(jobId);
        if (existing.isPresent() && isOk(existing.get().getStatus())) return;
        GeneratedCv cv = existing.orElseGet(() -> new GeneratedCv(jobId, language, null, provider));
        cv.setLanguage(language);
        cv.setProvider(provider);
        cv.setStatus(STATUS_NEEDS_INPUT);
        cv.setContentJson(null);
        cv.setHtmlText(null);
        cv.setPdfBytes(null);
        cv.setAtsWarning(null);
        cv.setPendingClarifications(pendingClarificationsJson);
        cv.setUpdatedAt(LocalDateTime.now());
        repository.save(cv);
    }

    /** Nulls the {@code pending_clarifications} column — called once a fresh attempt runs, whether it succeeds or asks again. No-op if the row is gone. */
    @Transactional
    public void clearPendingClarifications(String jobId) {
        repository.findByJobId(jobId).ifPresent(cv -> {
            cv.setPendingClarifications(null);
            repository.save(cv);
        });
    }

    /** NULL status predates the ERROR/NEEDS_INPUT states and counts as a working CV. */
    private boolean isOk(String status) {
        return status == null || STATUS_OK.equals(status);
    }

    /** Saves user-edited JSON content, keeping language/provider as-is; clears the now-stale rendered HTML/PDF. */
    @Transactional
    public Optional<GeneratedCv> updateContent(String jobId, String contentJson) {
        return repository.findByJobId(jobId).map(cv -> {
            cv.setContentJson(contentJson);
            cv.setStatus(STATUS_OK);
            cv.setHtmlText(null);
            cv.setPdfBytes(null);
            cv.setAtsWarning(null);
            cv.setUpdatedAt(LocalDateTime.now());
            return repository.save(cv);
        });
    }

    /**
     * Like {@link #updateRendered}, but for a render the ATS check judged blank/unreadable: keeps the
     * artifacts for inspection while flipping the row to {@code ERROR} so it never counts as a working
     * CV (excluded from {@link #findLatestWorking}, sync, and attach-by-copy candidates).
     */
    @Transactional
    public void updateRenderedUnusable(String jobId, String htmlText, byte[] pdfBytes, String atsWarning) {
        repository.findByJobId(jobId).ifPresent(cv -> {
            cv.setHtmlText(htmlText);
            cv.setPdfBytes(pdfBytes);
            cv.setAtsWarning(atsWarning);
            cv.setStatus(STATUS_ERROR);
            cv.setUpdatedAt(LocalDateTime.now());
            repository.save(cv);
        });
    }

    /**
     * Stores the rendered HTML/PDF pair for an existing generated CV plus the ATS-verification
     * outcome ({@code atsWarning} null = passed / not applicable), no-op if the row is gone.
     */
    @Transactional
    public void updateRendered(String jobId, String htmlText, byte[] pdfBytes, String atsWarning) {
        repository.findByJobId(jobId).ifPresent(cv -> {
            cv.setHtmlText(htmlText);
            cv.setPdfBytes(pdfBytes);
            cv.setAtsWarning(atsWarning);
            // New PDF bytes: bump the stamp so Android's file cache (keyed on it) re-downloads.
            cv.setUpdatedAt(LocalDateTime.now());
            repository.save(cv);
        });
    }

    /**
     * Backfills only the viewer HTML of an existing row, leaving {@code pdf_bytes}, the ATS outcome and
     * {@code updatedAt} untouched — a read path must never replace a stored PDF. No-op if the row is gone.
     */
    @Transactional
    public void updateHtml(String jobId, String htmlText) {
        repository.findByJobId(jobId).ifPresent(cv -> {
            cv.setHtmlText(htmlText);
            repository.save(cv);
        });
    }

    /** Stamps (jobId + updatedAt, no BLOB) of usable CVs with a rendered PDF — see {@code GeneratedCvSyncBuilder}. */
    @Transactional(readOnly = true)
    public java.util.List<GeneratedCvRepository.CvStamp> findSyncableStamps() {
        return repository.findSyncableStamps();
    }

    /** jobIds of every vacancy that currently has a usable generated CV — for the webapp table and Android sync. */
    @Transactional(readOnly = true)
    public java.util.List<String> findAllJobIds() {
        return repository.findAllJobIds();
    }

    /** jobIds whose last generation attempt failed (status=ERROR, no PDF available) — for the webapp table's error icon. */
    @Transactional(readOnly = true)
    public java.util.List<String> findErrorJobIds() {
        return repository.findErrorJobIds();
    }

    /** jobIds of successful CVs whose rendered PDF tripped the ATS-readability check — for the webapp table's warning icon. */
    @Transactional(readOnly = true)
    public java.util.List<String> findAtsWarningJobIds() {
        return repository.findAtsWarningJobIds();
    }

    /** jobIds whose last attempt asked the candidate to clarify (status=NEEDS_INPUT) — for the webapp table's clarification-pending icon. */
    @Transactional(readOnly = true)
    public java.util.List<String> findNeedsInputJobIds() {
        return repository.findNeedsInputJobIds();
    }

    @Transactional
    public void deleteByJobId(String jobId) {
        repository.deleteByJobId(jobId);
    }

    /**
     * Copies an already-generated CV from {@code sourceJobId} onto {@code targetJobId} — content,
     * language, provider, and the already-rendered HTML/PDF pair — overwriting whatever
     * {@code targetJobId} already had. Empty if {@code sourceJobId} has no {@link GeneratedCv} row.
     * The copied {@link GeneratedCv#getContentJson()} still names the source vacancy in its
     * {@code vacancy_title} field and the HTML/PDF still reflect that — callers that care (see
     * {@code CvGenerationService#attachCv}) are expected to patch the title and re-render afterward.
     */
    @Transactional
    public Optional<GeneratedCv> attachExistingCv(String targetJobId, String sourceJobId) {
        Optional<GeneratedCv> sourceOpt = repository.findByJobId(sourceJobId);
        if (sourceOpt.isEmpty()) return Optional.empty();
        GeneratedCv source = sourceOpt.get();
        GeneratedCv target = repository.findByJobId(targetJobId)
                .orElseGet(() -> new GeneratedCv(targetJobId, source.getLanguage(), source.getContentJson(), source.getProvider()));
        target.setLanguage(source.getLanguage());
        target.setContentJson(source.getContentJson());
        target.setProvider(source.getProvider());
        target.setStatus(STATUS_OK);
        target.setHtmlText(source.getHtmlText());
        target.setPdfBytes(source.getPdfBytes());
        target.setAtsWarning(source.getAtsWarning());
        target.setPendingClarifications(null);
        target.setUpdatedAt(LocalDateTime.now());
        return Optional.of(repository.save(target));
    }
}
