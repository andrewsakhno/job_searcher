package com.jobsearcher.manager;

import com.jobsearcher.model.GeneratedCoverLetter;
import com.jobsearcher.repository.GeneratedCoverLetterRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** @Transactional wrapper for {@link GeneratedCoverLetterRepository} — structural mirror of {@link GeneratedCvManager}. */
@Component
public class GeneratedCoverLetterManager {

    private final GeneratedCoverLetterRepository repository;

    public GeneratedCoverLetterManager(GeneratedCoverLetterRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<GeneratedCoverLetter> findByJobId(String jobId) {
        return repository.findByJobId(jobId);
    }

    /**
     * Inserts or overwrites the single generated cover letter for {@code jobId}. Any previously
     * stored rendered HTML/PDF is cleared — it belongs to the old JSON; the caller re-renders and
     * stores the new pair via {@link #updateRendered}.
     */
    @Transactional
    public GeneratedCoverLetter upsert(String jobId, String language, String contentJson, String provider) {
        GeneratedCoverLetter cl = repository.findByJobId(jobId)
                .map(existing -> {
                    existing.setLanguage(language);
                    existing.setContentJson(contentJson);
                    existing.setProvider(provider);
                    existing.setStatus("OK");
                    existing.setHtmlText(null);
                    existing.setPdfBytes(null);
                    existing.setAtsWarning(null);
                    existing.setUpdatedAt(LocalDateTime.now());
                    return existing;
                })
                .orElseGet(() -> new GeneratedCoverLetter(jobId, language, contentJson, provider));
        return repository.save(cl);
    }

    /**
     * Records a generation failure as an ERROR row (no PDF, {@code errorHtml} served in place of a
     * real letter) — but only if this vacancy has no {@code generated_cover_letters} row yet. A
     * failed retry never clobbers a pre-existing row; regeneration only replaces what's there on
     * its own success (see {@link #upsert}).
     */
    @Transactional
    public void markErrorIfAbsent(String jobId, String language, String provider, String errorHtml) {
        if (repository.findByJobId(jobId).isPresent()) return;
        GeneratedCoverLetter cl = new GeneratedCoverLetter(jobId, language, null, provider);
        cl.setStatus("ERROR");
        cl.setHtmlText(errorHtml);
        repository.save(cl);
    }

    /** Saves user-edited JSON content, keeping language/provider as-is; clears the now-stale rendered HTML/PDF. */
    @Transactional
    public Optional<GeneratedCoverLetter> updateContent(String jobId, String contentJson) {
        return repository.findByJobId(jobId).map(cl -> {
            cl.setContentJson(contentJson);
            cl.setStatus("OK");
            cl.setHtmlText(null);
            cl.setPdfBytes(null);
            cl.setAtsWarning(null);
            cl.setUpdatedAt(LocalDateTime.now());
            return repository.save(cl);
        });
    }

    /** Stores the rendered HTML/PDF pair plus the readability-verification outcome ({@code atsWarning} null = passed / not applicable); no-op if the row is gone. */
    @Transactional
    public void updateRendered(String jobId, String htmlText, byte[] pdfBytes, String atsWarning) {
        repository.findByJobId(jobId).ifPresent(cl -> {
            cl.setHtmlText(htmlText);
            cl.setPdfBytes(pdfBytes);
            cl.setAtsWarning(atsWarning);
            repository.save(cl);
        });
    }

    /** jobIds of every vacancy that currently has a usable generated cover letter — for the webapp table. */
    @Transactional(readOnly = true)
    public List<String> findAllJobIds() {
        return repository.findAllJobIds();
    }

    /** jobIds whose last generation attempt failed (status=ERROR, no PDF available) — for the webapp table's error icon. */
    @Transactional(readOnly = true)
    public List<String> findErrorJobIds() {
        return repository.findErrorJobIds();
    }

    /** jobIds of successful letters whose rendered PDF tripped the readability check — for the webapp table's warning icon. */
    @Transactional(readOnly = true)
    public List<String> findAtsWarningJobIds() {
        return repository.findAtsWarningJobIds();
    }

    @Transactional
    public void deleteByJobId(String jobId) {
        repository.deleteByJobId(jobId);
    }
}
