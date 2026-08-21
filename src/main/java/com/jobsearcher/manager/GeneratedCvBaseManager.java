package com.jobsearcher.manager;

import com.jobsearcher.model.GeneratedCvBase;
import com.jobsearcher.repository.GeneratedCvBaseRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Caches the vacancy-neutral base {@link com.jobsearcher.service.CvDocument} built by
 * {@code CvGenerationService}'s base+patch optimized generation path, keyed by
 * {@code (stateHash, language, provider)} — see {@link GeneratedCvBase}.
 */
@Component
public class GeneratedCvBaseManager {

    private final GeneratedCvBaseRepository repository;

    public GeneratedCvBaseManager(GeneratedCvBaseRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<GeneratedCvBase> findCached(String stateHash, String language, String provider) {
        return repository.findByStateHashAndLanguageAndProvider(stateHash, language, provider);
    }

    /** Inserts or overwrites the cached base document for this exact (stateHash, language, provider) triple. */
    @Transactional
    public void save(String stateHash, String language, String provider, String contentJson) {
        GeneratedCvBase row = repository.findByStateHashAndLanguageAndProvider(stateHash, language, provider)
                .orElseGet(GeneratedCvBase::new);
        row.setStateHash(stateHash);
        row.setLanguage(language);
        row.setProvider(provider);
        row.setContentJson(contentJson);
        row.setCreatedAt(LocalDateTime.now());
        repository.save(row);
    }

    /**
     * SHA-256 hex digest of everything the base document is derived from: the Master CV text, the
     * confirmed Knowledge Bank block, and the active base-generation prompt. Any edit to any of the
     * three — a Master CV rewrite, a newly confirmed Knowledge Bank fact, or a prompt tweak — changes
     * this hash and transparently invalidates every previously cached base (a fresh one is built on
     * the next miss), exactly like {@code cv_key_points_hash} does for the CV-match semantic cache.
     */
    public String buildStateHash(String masterCv, String knowledgeBankBlock, String basePrompt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((masterCv == null ? "" : masterCv).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update((knowledgeBankBlock == null ? "" : knowledgeBankBlock).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update((basePrompt == null ? "" : basePrompt).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
