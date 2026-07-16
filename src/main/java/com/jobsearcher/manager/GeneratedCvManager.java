package com.jobsearcher.manager;

import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.repository.GeneratedCvRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

@Component
public class GeneratedCvManager {

    private final GeneratedCvRepository repository;

    public GeneratedCvManager(GeneratedCvRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<GeneratedCv> findByJobId(String jobId) {
        return repository.findByJobId(jobId);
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
                    existing.setStatus("OK");
                    existing.setHtmlText(null);
                    existing.setPdfBytes(null);
                    existing.setUpdatedAt(LocalDateTime.now());
                    return existing;
                })
                .orElseGet(() -> new GeneratedCv(jobId, language, contentJson, provider));
        return repository.save(cv);
    }

    /**
     * Records a generation failure as an ERROR row (no PDF, {@code errorHtml} served in place of a
     * real CV) — but only if this vacancy has no {@code generated_cvs} row yet. A failed retry never
     * clobbers a pre-existing row, successful or not — regeneration only replaces what's there on
     * its own success (see {@link #upsert}), so a working CV/PDF is never lost to a later failure.
     */
    @Transactional
    public void markErrorIfAbsent(String jobId, String language, String provider, String errorHtml) {
        if (repository.findByJobId(jobId).isPresent()) return;
        GeneratedCv cv = new GeneratedCv(jobId, language, null, provider);
        cv.setStatus("ERROR");
        cv.setHtmlText(errorHtml);
        repository.save(cv);
    }

    /** Saves user-edited JSON content, keeping language/provider as-is; clears the now-stale rendered HTML/PDF. */
    @Transactional
    public Optional<GeneratedCv> updateContent(String jobId, String contentJson) {
        return repository.findByJobId(jobId).map(cv -> {
            cv.setContentJson(contentJson);
            cv.setStatus("OK");
            cv.setHtmlText(null);
            cv.setPdfBytes(null);
            cv.setUpdatedAt(LocalDateTime.now());
            return repository.save(cv);
        });
    }

    /** Stores the rendered HTML/PDF pair for an existing generated CV (no-op if the row is gone). */
    @Transactional
    public void updateRendered(String jobId, String htmlText, byte[] pdfBytes) {
        repository.findByJobId(jobId).ifPresent(cv -> {
            cv.setHtmlText(htmlText);
            cv.setPdfBytes(pdfBytes);
            repository.save(cv);
        });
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

    @Transactional
    public void deleteByJobId(String jobId) {
        repository.deleteByJobId(jobId);
    }
}
