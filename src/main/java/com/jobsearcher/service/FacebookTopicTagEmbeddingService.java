package com.jobsearcher.service;

import com.jobsearcher.service.llm.LLMAbstractEngine;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * RAG grounding store for {@link com.jobsearcher.model.FacebookTopicTag}: embeds each tag's text and
 * retrieves the ones most semantically similar to a post, so {@link FacebookPostRelevanceService} can
 * feed only the handful of relevant curated topics into its prompt instead of the whole (eventually
 * large) tag list. Same "manage it ourselves via JdbcTemplate, outside Hibernate's ddl-auto" idiom as
 * {@link VacancyScoreCacheService}, kept as its own table (rather than a column on {@code facebook_topic_tags})
 * so a re-tagged/edited text or a provider switch never leaves a stale vector silently attached to the row —
 * embeddings are looked up (and backfilled) per {@code (tag_id, provider, embedding_model)} the same way
 * {@link VacancyScoreCacheService} scopes its cache.
 */
@Service
public class FacebookTopicTagEmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(FacebookTopicTagEmbeddingService.class);
    private static final int EMBEDDING_DIM = 768;

    private final JdbcTemplate jdbcTemplate;
    private final RateLimiterService rateLimiterService;

    public FacebookTopicTagEmbeddingService(JdbcTemplate jdbcTemplate, RateLimiterService rateLimiterService) {
        this.jdbcTemplate = jdbcTemplate;
        this.rateLimiterService = rateLimiterService;
    }

    @PostConstruct
    void ensureSchema() {
        try {
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS facebook_topic_tag_embeddings (
                        id BIGSERIAL PRIMARY KEY,
                        tag_id BIGINT NOT NULL,
                        provider VARCHAR(20) NOT NULL,
                        embedding_model VARCHAR(100) NOT NULL,
                        embedding vector(%d) NOT NULL,
                        created_at TIMESTAMP NOT NULL DEFAULT now(),
                        UNIQUE (tag_id, provider, embedding_model)
                    )
                    """.formatted(EMBEDDING_DIM));
        } catch (Exception e) {
            log.warn("FacebookTopicTagEmbedding: could not ensure pgvector schema (extension not installed on this Postgres?) — topic RAG grounding disabled: {}", e.getMessage());
        }
    }

    public record ScoredTopic(String text, boolean positive, double distance) {}

    /**
     * (Re)embeds a single tag under the currently active engine's provider/model — best-effort, called
     * right after {@link com.jobsearcher.manager.FacebookTopicTagManager#upsert} by
     * {@link com.jobsearcher.web.FacebookGroupsController}. A failure here just means this tag won't
     * surface in {@link #findTopK} until the next backfill pass retries it.
     */
    public void embedAndStore(Long tagId, String text) {
        LLMAbstractEngine engine = rateLimiterService.getEngine();
        if (!engine.isConfigured()) return;
        try {
            storeEmbedding(tagId, engine, engine.embed(text));
        } catch (Exception e) {
            log.warn("FacebookTopicTagEmbedding: could not embed tagId={}: {}", tagId, e.getMessage());
        }
    }

    /**
     * The {@code k} tagged topics whose embedding is closest (cosine distance) to {@code postText} under
     * the currently active engine's provider/model — the RAG grounding fed into
     * {@link FacebookPostRelevanceService}'s prompt. Empty when the engine isn't configured, the pgvector
     * extension isn't available, or no tag has been embedded yet.
     */
    public List<ScoredTopic> findTopK(String postText, int k) {
        LLMAbstractEngine engine = rateLimiterService.getEngine();
        if (!engine.isConfigured()) return List.of();
        try {
            backfillMissing(engine);
            String vector = PgVectorUtil.toVectorLiteral(engine.embed(postText));
            return jdbcTemplate.query("""
                    SELECT t.text AS text, t.positive AS positive, e.embedding <=> ?::vector AS distance
                    FROM facebook_topic_tag_embeddings e
                    JOIN facebook_topic_tags t ON t.id = e.tag_id
                    WHERE e.provider = ? AND e.embedding_model = ?
                    ORDER BY distance ASC
                    LIMIT ?
                    """,
                    (rs, rowNum) -> new ScoredTopic(rs.getString("text"), rs.getBoolean("positive"), rs.getDouble("distance")),
                    vector, engine.getProviderId().name(), engine.getEmbeddingModelId(), k);
        } catch (Exception e) {
            log.warn("FacebookTopicTagEmbedding: findTopK failed, proceeding without grounding: {}", e.getMessage());
            return List.of();
        }
    }

    /** Embeds any tag that predates this feature (or was added while the engine was unconfigured) and has no vector yet for the current provider/model. */
    private void backfillMissing(LLMAbstractEngine engine) {
        List<Object[]> missing = jdbcTemplate.query("""
                SELECT t.id, t.text FROM facebook_topic_tags t
                WHERE NOT EXISTS (
                    SELECT 1 FROM facebook_topic_tag_embeddings e
                    WHERE e.tag_id = t.id AND e.provider = ? AND e.embedding_model = ?
                )
                """,
                (rs, rowNum) -> new Object[]{rs.getLong("id"), rs.getString("text")},
                engine.getProviderId().name(), engine.getEmbeddingModelId());
        for (Object[] row : missing) {
            try {
                storeEmbedding((Long) row[0], engine, engine.embed((String) row[1]));
            } catch (Exception e) {
                log.warn("FacebookTopicTagEmbedding: backfill failed for tagId={}: {}", row[0], e.getMessage());
            }
        }
    }

    private void storeEmbedding(Long tagId, LLMAbstractEngine engine, float[] embedding) {
        if (embedding.length != EMBEDDING_DIM) {
            log.warn("FacebookTopicTagEmbedding: unexpected embedding dim {} for tagId={}, skipping store", embedding.length, tagId);
            return;
        }
        jdbcTemplate.update("""
                INSERT INTO facebook_topic_tag_embeddings (tag_id, provider, embedding_model, embedding)
                VALUES (?, ?, ?, ?::vector)
                ON CONFLICT (tag_id, provider, embedding_model) DO UPDATE SET embedding = EXCLUDED.embedding
                """,
                tagId, engine.getProviderId().name(), engine.getEmbeddingModelId(), PgVectorUtil.toVectorLiteral(embedding));
    }
}
