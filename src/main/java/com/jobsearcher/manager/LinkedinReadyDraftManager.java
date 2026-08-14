package com.jobsearcher.manager;

import com.jobsearcher.model.LinkedinReadyDraft;
import com.jobsearcher.repository.LinkedinReadyDraftRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** CRUD/state-transitions around {@link LinkedinReadyDraft} — see its Javadoc for the overall flow. */
@Component
public class LinkedinReadyDraftManager {

    private final LinkedinReadyDraftRepository repository;

    public LinkedinReadyDraftManager(LinkedinReadyDraftRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public LinkedinReadyDraft create(String threadId, String threadUrl, String contactName, String folder,
                                      String replyText, boolean confident) {
        return repository.save(new LinkedinReadyDraft(threadId, threadUrl, contactName, folder, replyText, confident));
    }

    @Transactional(readOnly = true)
    public List<LinkedinReadyDraft> findNotSent() {
        return repository.findBySentFalseOrderByInsertedAtAsc();
    }

    /** Full history (every draft ever created), newest first — backs the Android LinkedIn Notifications tab. */
    @Transactional(readOnly = true)
    public List<LinkedinReadyDraft> findHistory() {
        return repository.findAllByOrderByInsertedAtDesc();
    }

    /** What the extension's poll (fast side-panel loop + the 1-min fallback alarm) looks for. */
    @Transactional(readOnly = true)
    public List<LinkedinReadyDraft> findPendingApproval() {
        return repository.findByApprovedForSendTrueAndSentFalse();
    }

    /** The candidate hit "Send" — from the webapp or the Android Notification tab, {@code editedText} null/blank if unchanged. */
    @Transactional
    public Optional<LinkedinReadyDraft> approveSend(Long id, String editedText) {
        return repository.findById(id).map(draft -> {
            if (editedText != null && !editedText.isBlank() && !editedText.equals(draft.getReplyText())) {
                draft.setApprovedText(editedText);
            }
            draft.setApprovedForSend(true);
            draft.setApprovedAt(LocalDateTime.now());
            return repository.save(draft);
        });
    }

    /** The extension actually clicked LinkedIn's Send button. */
    @Transactional
    public Optional<LinkedinReadyDraft> markSent(Long id) {
        return repository.findById(id).map(draft -> {
            draft.setSent(true);
            draft.setSentAt(LocalDateTime.now());
            return repository.save(draft);
        });
    }
}
