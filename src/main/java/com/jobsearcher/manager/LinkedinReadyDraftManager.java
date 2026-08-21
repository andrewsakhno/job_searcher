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

    /** See {@link LinkedinReadyDraft#question}. */
    @Transactional
    public LinkedinReadyDraft createQuestion(String threadId, String threadUrl, String contactName, String folder,
                                              String interpretation, String messagesJson) {
        return repository.save(LinkedinReadyDraft.question(threadId, threadUrl, contactName, folder, interpretation, messagesJson));
    }

    /** The candidate answered a {@link LinkedinReadyDraft#isNeedsAnswer()} question — see {@link LinkedinReadyDraft#resolveQuestion}. Empty if {@code id} doesn't exist or was already resolved/isn't a question. */
    @Transactional
    public Optional<LinkedinReadyDraft> resolveQuestion(Long id, String replyText) {
        return repository.findById(id).filter(LinkedinReadyDraft::isNeedsAnswer).map(draft -> {
            draft.resolveQuestion(replyText);
            return repository.save(draft);
        });
    }

    @Transactional(readOnly = true)
    public List<LinkedinReadyDraft> findNotSent() {
        return repository.findBySentFalseOrderByInsertedAtAsc();
    }

    @Transactional(readOnly = true)
    public Optional<LinkedinReadyDraft> findById(Long id) {
        return repository.findById(id);
    }

    /** See {@link LinkedinReadyDraftRepository#findFirstByThreadIdAndSentFalseOrderByInsertedAtDesc}. */
    @Transactional(readOnly = true)
    public Optional<LinkedinReadyDraft> findOutstanding(String threadId) {
        return threadId == null || threadId.isBlank()
                ? Optional.empty()
                : repository.findFirstByThreadIdAndSentFalseOrderByInsertedAtDesc(threadId);
    }

    /** Full history (every non-dismissed draft ever created), newest first — backs the Android LinkedIn Notifications tab. */
    @Transactional(readOnly = true)
    public List<LinkedinReadyDraft> findHistory() {
        return repository.findByDismissedFalseOrderByInsertedAtDesc();
    }

    /** What the extension's poll (fast side-panel loop + the 1-min fallback alarm) looks for. */
    @Transactional(readOnly = true)
    public List<LinkedinReadyDraft> findPendingApproval() {
        return repository.findByApprovedForSendTrueAndSentFalseAndCancelledFalse();
    }

    /** Ids of still-unsent drafts the candidate has cancelled — see {@link LinkedinReadyDraftRepository#findByCancelledTrueAndSentFalse()}. */
    @Transactional(readOnly = true)
    public List<Long> findCancelledIds() {
        return repository.findByCancelledTrueAndSentFalse().stream().map(LinkedinReadyDraft::getId).toList();
    }

    /** The candidate marked (or un-marked) a draft "don't send this" — from the webapp's Recent activity chat view or Android. See {@link LinkedinReadyDraft#setCancelled}. */
    @Transactional
    public Optional<LinkedinReadyDraft> setCancelled(Long id, boolean cancelled) {
        return repository.findById(id).map(draft -> {
            draft.setCancelled(cancelled);
            return repository.save(draft);
        });
    }

    /** The candidate hit "Send" — from the webapp or the Android LinkedIn Notifications tab, {@code editedText} null/blank if unchanged. */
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

    /** Swiped away on Android's merged LinkedIn Notifications tab — hides it from {@link #findHistory()} going forward; doesn't touch the send workflow. */
    @Transactional
    public void dismiss(Long id) {
        repository.findById(id).ifPresent(draft -> {
            draft.setDismissed(true);
            draft.setDismissedAt(LocalDateTime.now());
            repository.save(draft);
        });
    }
}
