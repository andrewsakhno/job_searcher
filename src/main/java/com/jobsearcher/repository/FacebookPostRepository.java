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
}
