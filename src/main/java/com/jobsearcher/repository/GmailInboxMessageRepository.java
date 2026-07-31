package com.jobsearcher.repository;

import com.jobsearcher.model.GmailInboxMessage;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * CRUD + the paginated per-user lookup for {@link GmailInboxMessage} backing the "Вся почта" tab on
 * {@code /applications}. Newest-first ordering ({@code receivedAt} desc, then {@code id} desc as a stable
 * tie-breaker for messages sharing a timestamp).
 */
public interface GmailInboxMessageRepository extends JpaRepository<GmailInboxMessage, Long> {

    /** One page of this user's examined inbox messages, newest first. */
    Page<GmailInboxMessage> findAllByUserIdOrderByReceivedAtDescIdDesc(Long userId, Pageable pageable);

    boolean existsByUserIdAndGmailMessageId(Long userId, String gmailMessageId);

    Optional<GmailInboxMessage> findByUserIdAndGmailMessageId(Long userId, String gmailMessageId);

    /**
     * Every {@code gmailMessageId} this user already has a row for, restricted to {@code candidateIds} —
     * the bulk diff behind {@code GmailInboxSyncService}'s "list ids, compare against what's already in
     * the DB" step (one query instead of one {@code exists} check per candidate id).
     */
    @Query("select m.gmailMessageId from GmailInboxMessage m where m.userId = :userId and m.gmailMessageId in :candidateIds")
    List<String> findExistingGmailMessageIds(@Param("userId") Long userId, @Param("candidateIds") Collection<String> candidateIds);
}
