package com.jobsearcher.repository;

import com.jobsearcher.model.FacebookPost;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface FacebookPostRepository extends JpaRepository<FacebookPost, Long>, JpaSpecificationExecutor<FacebookPost> {

    boolean existsByExternalPostId(String externalPostId);

    List<FacebookPost> findByScrapedAtAfterOrderByScrapedAtDesc(LocalDateTime cutoff);

    @Query("""
            SELECT DISTINCT p.groupName FROM FacebookPost p
            WHERE p.scrapedAt > :cutoff AND p.groupName IS NOT NULL AND p.groupName <> ''
            """)
    List<String> findDistinctGroupNames(@Param("cutoff") LocalDateTime cutoff);

    @Query("""
            SELECT DISTINCT p.author FROM FacebookPost p
            WHERE p.scrapedAt > :cutoff AND p.author IS NOT NULL AND p.author <> ''
            """)
    List<String> findDistinctAuthors(@Param("cutoff") LocalDateTime cutoff);

    /** Ids eligible for a background summarize backfill — same eligibility shape as {@code FacebookPostSummaryService#enqueueIfEligible}, queried in bulk instead of loading full entities. */
    @Query("""
            SELECT p.id FROM FacebookPost p
            WHERE p.deleted = false AND p.summaryText IS NULL
              AND (p.summaryCleared IS NULL OR p.summaryCleared = false)
              AND p.text IS NOT NULL AND p.text <> ''
            """)
    List<Long> findIdsMissingSummary();

    /** Ids eligible for a background relevance-scoring backfill — same eligibility shape as {@code FacebookPostRelevanceService#enqueueIfEligible}, queried in bulk instead of loading full entities. Excludes posts hidden from Android's FB Groups pill (see {@code FacebookPost#isHidden()}) — they don't participate in relevance at all. */
    @Query("""
            SELECT p.id FROM FacebookPost p
            WHERE p.deleted = false AND p.relevanceScore IS NULL
              AND (p.relevanceCleared IS NULL OR p.relevanceCleared = false)
              AND (p.hidden IS NULL OR p.hidden = false)
              AND p.text IS NOT NULL AND p.text <> ''
            """)
    List<Long> findIdsMissingRelevance();
}
