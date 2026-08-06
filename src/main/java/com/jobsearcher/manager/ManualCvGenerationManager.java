package com.jobsearcher.manager;

import com.jobsearcher.model.ManualCvGeneration;
import com.jobsearcher.repository.ManualCvGenerationRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Caches results of the "Generate CV from pasted vacancy text" flow, keyed by a SHA-256 hash of the
 * (description, language) pair rather than a jobId — see {@link ManualCvGeneration}. Lets
 * {@code CvGenerationService#doGenerateManual} skip the LLM call entirely when the candidate
 * re-opens the modal with the exact same unmodified pasted text.
 */
@Component
public class ManualCvGenerationManager {

    private final ManualCvGenerationRepository repository;

    public ManualCvGenerationManager(ManualCvGenerationRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<ManualCvGeneration> findCached(String description, String language) {
        return repository.findByDescriptionHash(hash(description, language));
    }

    /** Inserts or overwrites the cached result for this exact (description, language) pair. */
    @Transactional
    public void save(String description, String language, String contentJson, String html) {
        String hash = hash(description, language);
        ManualCvGeneration row = repository.findByDescriptionHash(hash).orElseGet(ManualCvGeneration::new);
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
