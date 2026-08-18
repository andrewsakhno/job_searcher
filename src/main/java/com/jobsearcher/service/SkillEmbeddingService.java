package com.jobsearcher.service;

import com.jobsearcher.service.llm.LLMAbstractEngine;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * pgvector-backed cache of skill-name embeddings, shared by {@link VectorMatchService} for both the
 * candidate's own skill list and a vacancy's structured {@code skills} tags — a skill name (e.g.
 * "Kubernetes") embeds the same regardless of which vacancy or candidate profile it came from, so
 * caching by normalized text avoids re-embedding the same handful of hundred terms on every score.
 * Same "manage it ourselves via JdbcTemplate, outside Hibernate's ddl-auto" idiom as {@link
 * KnowledgeBankEntryEmbeddingService}, except keyed by skill text rather than a foreign-key id, since
 * candidate skills aren't necessarily rows in the {@code skills} vocabulary table.
 */
@Service
public class SkillEmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(SkillEmbeddingService.class);
    private static final int EMBEDDING_DIM = 768;

    private final JdbcTemplate jdbcTemplate;

    public SkillEmbeddingService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    void ensureSchema() {
        try {
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS skill_embeddings (
                        id BIGSERIAL PRIMARY KEY,
                        skill_text VARCHAR(255) NOT NULL,
                        provider VARCHAR(20) NOT NULL,
                        embedding_model VARCHAR(100) NOT NULL,
                        embedding vector(%d) NOT NULL,
                        created_at TIMESTAMP NOT NULL DEFAULT now(),
                        UNIQUE (skill_text, provider, embedding_model)
                    )
                    """.formatted(EMBEDDING_DIM));
        } catch (Exception e) {
            log.warn("SkillEmbedding: could not ensure pgvector schema (extension not installed on this Postgres?) — vector match disabled: {}", e.getMessage());
        }
    }

    /** Normalized (lower+trim) skill text -> embedding, for every name in {@code skillTexts} that resolved — a name whose {@code embed()} call fails is simply absent, and the caller treats that the same as "no candidate skill close enough". */
    public Map<String, float[]> embedAll(LLMAbstractEngine engine, Collection<String> skillTexts) {
        Map<String, float[]> result = new LinkedHashMap<>();
        for (String raw : new LinkedHashSet<>(skillTexts)) {
            String text = normalize(raw);
            if (text.isEmpty()) continue;
            float[] embedding = findCached(engine, text);
            if (embedding == null) {
                embedding = embedAndStore(engine, text);
            }
            if (embedding != null) result.put(text, embedding);
        }
        return result;
    }

    static String normalize(String text) {
        return text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
    }

    private float[] findCached(LLMAbstractEngine engine, String text) {
        List<String> rows = jdbcTemplate.query("""
                SELECT embedding::text FROM skill_embeddings
                WHERE skill_text = ? AND provider = ? AND embedding_model = ?
                """,
                (rs, rowNum) -> rs.getString(1),
                text, engine.getProviderId().name(), engine.getEmbeddingModelId());
        return rows.isEmpty() ? null : parseVectorLiteral(rows.get(0));
    }

    private float[] embedAndStore(LLMAbstractEngine engine, String text) {
        try {
            float[] embedding = engine.embed(text);
            if (embedding.length != EMBEDDING_DIM) {
                log.warn("SkillEmbedding: unexpected embedding dim {} for skill \"{}\", skipping", embedding.length, text);
                return null;
            }
            jdbcTemplate.update("""
                    INSERT INTO skill_embeddings (skill_text, provider, embedding_model, embedding)
                    VALUES (?, ?, ?, ?::vector)
                    ON CONFLICT (skill_text, provider, embedding_model) DO UPDATE SET embedding = EXCLUDED.embedding
                    """,
                    text, engine.getProviderId().name(), engine.getEmbeddingModelId(), PgVectorUtil.toVectorLiteral(embedding));
            return embedding;
        } catch (Exception e) {
            log.warn("SkillEmbedding: embed failed for skill \"{}\": {}", text, e.getMessage());
            return null;
        }
    }

    private static float[] parseVectorLiteral(String literal) {
        String trimmed = literal.substring(1, literal.length() - 1);
        if (trimmed.isBlank()) return new float[0];
        String[] parts = trimmed.split(",");
        float[] result = new float[parts.length];
        for (int i = 0; i < parts.length; i++) result[i] = Float.parseFloat(parts[i]);
        return result;
    }
}
