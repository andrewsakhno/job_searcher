package com.jobsearcher.manager;

import com.jobsearcher.model.GmailSeenMessage;
import com.jobsearcher.repository.GmailSeenMessageRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Thin {@code @Transactional} wrapper around {@link GmailSeenMessageRepository}, matching the
 * manager/repository convention used across this codebase (e.g. {@code JobApplicationEmailMatchManager}).
 * The read/write surface for the per-user Gmail "already examined" skip-list.
 */
@Component
public class GmailSeenMessageManager {

    private final GmailSeenMessageRepository repository;

    public GmailSeenMessageManager(GmailSeenMessageRepository repository) {
        this.repository = repository;
    }

    /** Whether this user has already examined this Gmail message on a previous scan. */
    @Transactional(readOnly = true)
    public boolean isSeen(Long userId, String gmailMessageId) {
        return repository.existsByUserIdAndGmailMessageId(userId, gmailMessageId);
    }

    /**
     * Records that this user has now examined this Gmail message, so a future scan skips it before any
     * fetch. Defensively guarded by a check-before-insert (cheap, and harmless if the caller already
     * checked {@link #isSeen}) — there is no DB unique constraint, matching the {@code JobApplicationEmailMatch}
     * precedent.
     */
    @Transactional
    public void markSeen(Long userId, String gmailMessageId) {
        if (repository.existsByUserIdAndGmailMessageId(userId, gmailMessageId)) return;
        repository.save(new GmailSeenMessage(userId, gmailMessageId));
    }
}
