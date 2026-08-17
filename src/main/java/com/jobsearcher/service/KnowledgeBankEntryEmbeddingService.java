package com.jobsearcher.service;

import com.jobsearcher.service.llm.LLMAbstractEngine;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * RAG grounding store for {@code KnowledgeBankEntry}: embeds each candidate-confirmed fact
 * (skill + its {@code aiAssistantResult}/{@code description}, same text {@code CvGenerationService
 * #knowledgeBankBlock} injects) and retrieves the ones most semantically similar to a vacancy, so
 * {@link CvMatchService} can ground its score prompt with specific, candidate-vouched-for evidence
 * instead of (or on top of) the static {@code cv_key_points} summary — see {@link #findTopK}. Same
 * "manage it ourselves via JdbcTemplate, outside Hibernate's ddl-auto" idiom, and the same
 * structure, as {@link FacebookTopicTagEmbeddingService} (that one grounds FB-relevance prompts with
 * topic tags; this one grounds CV-match prompts with knowledge-bank facts).
 */
@Service
public class KnowledgeBankEntryEmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBankEntryEmbeddingService.class);
    private static final int EMBEDDING_DIM = 768;

    private final JdbcTemplate jdbcTemplate;

    public KnowledgeBankEntryEmbeddingService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    void ensureSchema() {
        try {
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS knowledge_bank_entry_embeddings (
                        id BIGSERIAL PRIMARY KEY,
                        entry_id BIGINT NOT NULL,
                        provider VARCHAR(20) NOT NULL,
                        embedding_model VARCHAR(100) NOT NULL,
                        embedding vector(%d) NOT NULL,
                        created_at TIMESTAMP NOT NULL DEFAULT now(),
                        UNIQUE (entry_id, provider, embedding_model)
                    )
                    """.formatted(EMBEDDING_DIM));
        } catch (Exception e) {
            log.warn("KnowledgeBankEntryEmbedding: could not ensure pgvector schema (extension not installed on this Postgres?) — RAG grounding disabled: {}", e.getMessage());
        }
    }

    public record RetrievedEntry(String project, String skill, String text, double distance) {}

    /**
     * The {@code k} confirmed knowledge-bank entries whose embedding is closest (cosine distance) to
     * {@code queryEmbedding} under {@code engine}'s provider/model. {@code queryEmbedding} is supplied
     * by the caller (rather than text re-embedded here) since {@link CvMatchService} already embeds
     * the vacancy description once for {@link VacancyScoreCacheService} — no need to spend a second
     * embedding call on the same text. Empty when the pgvector extension isn't available or no entry
     * has been embedded yet.
     */
    public List<RetrievedEntry> findTopK(LLMAbstractEngine engine, float[] queryEmbedding, int k) {
        try {
            backfillMissing(engine);
            String vector = PgVectorUtil.toVectorLiteral(queryEmbedding);
            return jdbcTemplate.query("""
                    SELECT e.project AS project, e.skill AS skill,
                           COALESCE(NULLIF(e.ai_assistant_result, ''), e.description) AS text,
                           v.embedding <=> ?::vector AS distance
                    FROM knowledge_bank_entry_embeddings v
                    JOIN knowledge_bank_entries e ON e.id = v.entry_id
                    WHERE v.provider = ? AND v.embedding_model = ?
                    ORDER BY distance ASC
                    LIMIT ?
                    """,
                    (rs, rowNum) -> new RetrievedEntry(rs.getString("project"), rs.getString("skill"),
                            rs.getString("text"), rs.getDouble("distance")),
                    vector, engine.getProviderId().name(), engine.getEmbeddingModelId(), k);
        } catch (Exception e) {
            log.warn("KnowledgeBankEntryEmbedding: findTopK failed, proceeding without RAG grounding: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * Embeds any confirmed entry (same {@code status IS NULL OR 'CONFIRMED'} convention as
     * {@code KnowledgeBankEntryRepository#findAllConfirmedOrderByProjectAscSkillAsc}) that predates
     * this feature, was edited since its last embedding, or was added while the engine was
     * unconfigured. A failure on one row just means it won't surface in {@link #findTopK} until the
     * next call retries it.
     */
    private void backfillMissing(LLMAbstractEngine engine) {
        List<Object[]> missing = jdbcTemplate.query("""
                SELECT e.id, e.skill, COALESCE(NULLIF(e.ai_assistant_result, ''), e.description) AS text
                FROM knowledge_bank_entries e
                WHERE (e.status IS NULL OR e.status = 'CONFIRMED')
                AND NOT EXISTS (
                    SELECT 1 FROM knowledge_bank_entry_embeddings v
                    WHERE v.entry_id = e.id AND v.provider = ? AND v.embedding_model = ?
                )
                """,
                (rs, rowNum) -> new Object[]{rs.getLong("id"), rs.getString("skill"), rs.getString("text")},
                engine.getProviderId().name(), engine.getEmbeddingModelId());
        for (Object[] row : missing) {
            try {
                String text = (String) row[2];
                if (text == null || text.isBlank()) continue;
                storeEmbedding((Long) row[0], engine, engine.embed(row[1] + ": " + text));
            } catch (Exception e) {
                log.warn("KnowledgeBankEntryEmbedding: backfill failed for entryId={}: {}", row[0], e.getMessage());
            }
        }
    }

    private void storeEmbedding(Long entryId, LLMAbstractEngine engine, float[] embedding) {
        if (embedding.length != EMBEDDING_DIM) {
            log.warn("KnowledgeBankEntryEmbedding: unexpected embedding dim {} for entryId={}, skipping store", embedding.length, entryId);
            return;
        }
        jdbcTemplate.update("""
                INSERT INTO knowledge_bank_entry_embeddings (entry_id, provider, embedding_model, embedding)
                VALUES (?, ?, ?, ?::vector)
                ON CONFLICT (entry_id, provider, embedding_model) DO UPDATE SET embedding = EXCLUDED.embedding
                """,
                entryId, engine.getProviderId().name(), engine.getEmbeddingModelId(), PgVectorUtil.toVectorLiteral(embedding));
    }
}
