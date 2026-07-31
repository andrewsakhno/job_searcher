package com.jobsearcher.repository;

import com.jobsearcher.model.GmailSeenMessage;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * CRUD + the seen-check lookup for {@link GmailSeenMessage}. Mirrors the service-layer-dedup idiom of
 * {@code JobApplicationEmailMatchRepository} (no DB unique constraint; a derived existence query guards
 * the insert).
 */
public interface GmailSeenMessageRepository extends JpaRepository<GmailSeenMessage, Long> {

    /** Service-layer skip guard: whether this user has already examined this exact Gmail message. */
    boolean existsByUserIdAndGmailMessageId(Long userId, String gmailMessageId);
}
