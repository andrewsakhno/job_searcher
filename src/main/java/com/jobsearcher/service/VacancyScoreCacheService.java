package com.jobsearcher.service;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.llm.LlmProvider;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Semantic cache for {@link CvMatchService}: a vacancy whose description embeds very close to one
 * already scored by the LLM (same CV key points, same embedding provider/model) reuses that score
 * instead of spending another LLM call. Backed by a pgvector-enabled Postgres ({@code vector}
 * extension) via a plain {@code vacancy_score_cache} table — kept outside Hibernate's {@code ddl-auto}
 * (which has no notion of the {@code vector} column type) and instead created/verified here with raw
 * SQL, the same "manage it ourselves via JdbcTemplate" pattern {@link VacancySpecService} already uses
 * for its one hand-rolled query.
 */
@Service
public class VacancyScoreCacheService {

    private static final Logger log = LoggerFactory.getLogger(VacancyScoreCacheService.class);

    /** Both currently supported embedding models (Gemini {@code gemini-embedding-001}, truncated to 768 dims via {@code outputDimensionality}; Ollama {@code nomic-embed-text}, natively 768-dim) output 768-dim vectors; a model producing a different size fails the insert/query below and is treated as "cache unavailable" by the caller. */
    private static final int EMBEDDING_DIM = 768;

    private final JdbcTemplate jdbcTemplate;

    public VacancyScoreCacheService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    void ensureSchema() {
        try {
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS vacancy_score_cache (
                        id BIGSERIAL PRIMARY KEY,
                        cv_key_points_hash VARCHAR(64) NOT NULL,
                        provider VARCHAR(20) NOT NULL,
                        embedding_model VARCHAR(100) NOT NULL,
                        embedding vector(%d) NOT NULL,
                        score INTEGER NOT NULL,
                        matches TEXT,
                        differences TEXT,
                        required_skills TEXT,
                        created_at TIMESTAMP NOT NULL DEFAULT now()
                    )
                    """.formatted(EMBEDDING_DIM));
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_vacancy_score_cache_lookup
                    ON vacancy_score_cache (cv_key_points_hash, provider, embedding_model)
                    """);
        } catch (Exception e) {
            log.warn("VacancyScoreCache: could not ensure pgvector schema (extension not installed on this Postgres?) — semantic cache disabled: {}", e.getMessage());
        }
    }

    public record CachedResult(Integer score, String matchesRaw, String differencesRaw, String requiredSkillsRaw) {}

    /** SHA-256 hex of the CV key points text — part of the lookup key, since a score is only reusable while the candidate's key points haven't changed. */
    public static String hashCvKeyPoints(String cvKeyPoints) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((cvKeyPoints == null ? "" : cvKeyPoints).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * The closest cached entry for the same candidate/provider/embedding-model, if its cosine
     * distance ({@code embedding <=> query}, 0 = identical, 2 = opposite) is within {@code maxDistance}.
     */
    public Optional<CachedResult> findSimilar(LlmProvider provider, String embeddingModel,
                                               String cvKeyPointsHash, float[] embedding, double maxDistance) {
        String vector = PgVectorUtil.toVectorLiteral(embedding);
        List<CachedResult> rows = jdbcTemplate.query("""
                SELECT score, matches, differences, required_skills, embedding <=> ?::vector AS distance
                FROM vacancy_score_cache
                WHERE cv_key_points_hash = ? AND provider = ? AND embedding_model = ?
                ORDER BY distance ASC
                LIMIT 1
                """,
                (rs, rowNum) -> {
                    double distance = rs.getDouble("distance");
                    if (distance > maxDistance) return null;
                    return new CachedResult(rs.getInt("score"), rs.getString("matches"),
                            rs.getString("differences"), rs.getString("required_skills"));
                },
                vector, cvKeyPointsHash, provider.name(), embeddingModel);
        return rows.stream().filter(java.util.Objects::nonNull).findFirst();
    }

    /** Inserts a new cache entry only when the job actually has a parsed score — an unparseable/garbage LLM answer must never be reused for a similar future vacancy. */
    public void storeIfScored(JobPosting job, float[] embedding, String cvKeyPointsHash,
                               LlmProvider provider, String embeddingModel) {
        Integer score = job.getCvMatchScore();
        if (score == null) return;
        jdbcTemplate.update("""
                INSERT INTO vacancy_score_cache
                    (cv_key_points_hash, provider, embedding_model, embedding, score, matches, differences, required_skills)
                VALUES (?, ?, ?, ?::vector, ?, ?, ?, ?)
                """,
                cvKeyPointsHash, provider.name(), embeddingModel, PgVectorUtil.toVectorLiteral(embedding),
                score, job.getCvMatchMatchesRaw(), job.getCvMatchDifferencesRaw(), job.getCvMatchRequiredSkillsRaw());
    }
}
