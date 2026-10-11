package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinPost;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface LinkedinPostRepository extends JpaRepository<LinkedinPost, Long> {

    Optional<LinkedinPost> findByExternalId(String externalId);

    /** Newest non-deleted posts — what a device should hold. */
    @Query("SELECT p FROM LinkedinPost p WHERE p.deleted IS NULL OR p.deleted = false ORDER BY p.scrapedAt DESC")
    List<LinkedinPost> findVisible(Pageable pageable);
}
