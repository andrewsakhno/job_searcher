package com.jobsearcher.manager;

import com.jobsearcher.model.ManualCoverLetterGeneration;
import com.jobsearcher.repository.ManualCoverLetterGenerationRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Caches results of the "Cover letter" tab in the "Generate CV from pasted vacancy text" flow,
 * keyed by a SHA-256 hash of the (description, language) pair — structural twin of
 * {@link ManualCvGenerationManager}. Lets {@code CoverLetterGenerationService#doGenerateManual}
 * skip the LLM call entirely when the candidate re-opens the modal (or the preview modal re-renders
 * on a cache-hit CV) with the exact same unmodified pasted text.
 */
@Component
public class ManualCoverLetterGenerationManager {

    private final ManualCoverLetterGenerationRepository repository;

    public ManualCoverLetterGenerationManager(ManualCoverLetterGenerationRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<ManualCoverLetterGeneration> findCached(String description, String language) {
        return repository.findByDescriptionHash(hash(description, language));
    }

    /** Inserts or overwrites the cached result for this exact (description, language) pair. */
    @Transactional
    public void save(String description, String language, String contentJson, String html) {
        String hash = hash(description, language);
        ManualCoverLetterGeneration row = repository.findByDescriptionHash(hash).orElseGet(ManualCoverLetterGeneration::new);
        row.setDescriptionHash(hash);
        row.setLanguage(language);
        row.setContentJson(contentJson);
        row.setHtmlText(html);
        row.setCreatedAt(LocalDateTime.now());
        repository.save(row);
    }

    /** Deletes the cached result for this (description, language) pair, if any — the "Clear" button's DB counterpart. */
    @Transactional
    public void clear(String description, String language) {
        repository.deleteByDescriptionHash(hash(description, language));
    }

    private String hash(String description, String language) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((language == null ? "" : language).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update((description == null ? "" : description).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
