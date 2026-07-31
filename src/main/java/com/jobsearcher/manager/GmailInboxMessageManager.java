package com.jobsearcher.manager;

import com.jobsearcher.model.GmailInboxMessage;
import com.jobsearcher.repository.GmailInboxMessageRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Thin {@code @Transactional} wrapper around {@link GmailInboxMessageRepository}, matching the
 * manager/repository convention used across this codebase (e.g. {@link GmailSeenMessageManager}). The
 * read/write surface for the per-user "all inbox mail" store behind the "Вся почта" tab.
 *
 * <p>Two independent writers populate this table: {@link com.jobsearcher.service.ApplicationEmailMatchService
 * #checkForNewMatches()} (full content, as a side effect of its own scan) and the lighter {@link
 * com.jobsearcher.service.GmailInboxSyncService} (metadata-only stub rows, body filled in later by {@link
 * com.jobsearcher.service.GmailContentFetchQueue}). {@link #saveIfAbsent} is what keeps the two from ever
 * inserting a duplicate row for the same message id.
 */
@Component
public class GmailInboxMessageManager {

    private final GmailInboxMessageRepository repository;

    public GmailInboxMessageManager(GmailInboxMessageRepository repository) {
        this.repository = repository;
    }

    /**
     * Records one examined Gmail message (matched or not) — but only if this user doesn't already have a
     * row for this {@code gmailMessageId}. Both writers into this table (the full {@code checkForNewMatches}
     * scan and the lightweight metadata-only refresh) can independently discover the same message, so this
     * check-before-insert is what keeps a message from ending up with two rows.
     */
    @Transactional
    public void saveIfAbsent(GmailInboxMessage message) {
        if (repository.existsByUserIdAndGmailMessageId(message.getUserId(), message.getGmailMessageId())) return;
        repository.save(message);
    }

    /** This user's subset of {@code candidateIds} that already have an inbox row — the bulk list/diff step. */
    @Transactional(readOnly = true)
    public Set<String> existingIds(Long userId, Collection<String> candidateIds) {
        if (candidateIds.isEmpty()) return Set.of();
        return new HashSet<>(repository.findExistingGmailMessageIds(userId, candidateIds));
    }

    /** Writes the fetched body back onto an existing stub row, flipping its status to FETCHED/FAILED. */
    @Transactional
    public void updateBody(Long userId, String gmailMessageId, String bodyText, String status) {
        Optional<GmailInboxMessage> existing = repository.findByUserIdAndGmailMessageId(userId, gmailMessageId);
        if (existing.isEmpty()) return;
        GmailInboxMessage row = existing.get();
        row.setBodyText(bodyText);
        row.setContentStatus(status);
        repository.save(row);
    }

    /**
     * Flips only the {@code contentStatus} column on an existing row (e.g. to {@code QUEUED}/{@code REQUESTED}),
     * leaving {@link GmailInboxMessage#getBodyText() bodyText} untouched — so a status transition never clobbers
     * an already-fetched body. Same lookup/save idiom as {@link #updateBody}, minus the body write.
     */
    @Transactional
    public void updateStatus(Long userId, String gmailMessageId, String contentStatus) {
        Optional<GmailInboxMessage> existing = repository.findByUserIdAndGmailMessageId(userId, gmailMessageId);
        if (existing.isEmpty()) return;
        GmailInboxMessage row = existing.get();
        row.setContentStatus(contentStatus);
        repository.save(row);
    }

    /** One row by (userId, gmailMessageId) — backs the single-row poll endpoint. */
    @Transactional(readOnly = true)
    public Optional<GmailInboxMessage> findByGmailMessageId(Long userId, String gmailMessageId) {
        return repository.findByUserIdAndGmailMessageId(userId, gmailMessageId);
    }

    /** One row by its own primary key — used by {@code ApplicationsController}'s row-level endpoints. */
    @Transactional(readOnly = true)
    public Optional<GmailInboxMessage> findById(Long id) {
        return repository.findById(id);
    }

    /** One newest-first page of this user's examined inbox messages. */
    @Transactional(readOnly = true)
    public Page<GmailInboxMessage> findPage(Long userId, Pageable pageable) {
        return repository.findAllByUserIdOrderByReceivedAtDescIdDesc(userId, pageable);
    }
}
