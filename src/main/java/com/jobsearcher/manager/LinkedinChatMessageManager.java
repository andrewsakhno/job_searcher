package com.jobsearcher.manager;

import com.jobsearcher.model.LinkedinChatMessage;
import com.jobsearcher.model.LinkedinMessageStatus;
import com.jobsearcher.repository.LinkedinChatMessageRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Durable per-message transcript behind {@link com.jobsearcher.model.LinkedinManagedContact} — see
 * {@link LinkedinChatMessage} for how the extension's always-full-thread scrapes get turned into an
 * append-only log via {@link #appendNew}.
 */
@Component
public class LinkedinChatMessageManager {

    private final LinkedinChatMessageRepository repository;
    private final TransactionTemplate transactionTemplate;

    /**
     * Per-thread monitor guarding the read-count-then-insert-at-that-position sequence shared by
     * {@link #appendNew}, {@link #createDraft} and {@link #recordSent} — without it, a scrape and a
     * just-generated draft racing on the same thread can both read the same {@code countByThreadId}/
     * {@code existingRows.size()} and collide on the {@code (thread_id, position)} unique constraint.
     * A plain {@code synchronized} block alone isn't enough here: {@code @Transactional}'s own commit
     * runs in the AOP proxy *after* the annotated method returns, i.e. after this monitor would already
     * be released, so a second thread could acquire the lock, run its own read-committed
     * {@code countByThreadId}, and still not see the first thread's not-yet-committed insert — same
     * collision, just moved from the Java lock to the DB transaction boundary. Each method below instead
     * runs its whole body through {@link #transactionTemplate} *inside* the synchronized block, so the
     * transaction (and its commit) is fully finished before the monitor is released — confirmed live via
     * three near-simultaneous replies on one fast-moving thread each silently losing their
     * {@code linkedin_chat_messages} row despite {@code linkedin_ready_drafts.sent=true} (recorded but
     * caught by the generic catch in {@code LinkedinChatReplyService#recordReadyDraftAndNotify}), 2026-09-07.
     */
    private final Map<String, Object> threadLocks = new ConcurrentHashMap<>();

    public LinkedinChatMessageManager(LinkedinChatMessageRepository repository, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    private Object lockFor(String threadId) {
        return threadLocks.computeIfAbsent(threadId, k -> new Object());
    }

    /**
     * {@code messages} is the freshly scraped, oldest-first, full transcript for {@code threadId}.
     * Positions already backed by a row are normally left alone — except a still-{@link
     * LinkedinMessageStatus#DRAFT} row (see {@link #createDraft}) sitting at that slot, which this
     * promotes to {@link LinkedinMessageStatus#SEND} in place (reconciling its text, in case the
     * candidate edited it before sending) instead of being re-inserted. Anything past the already-stored
     * rows is new. Safe to call repeatedly with the same or a growing list. Returns both the newly
     * inserted rows and any row just promoted from draft to sent — a caller treats either as "genuinely
     * new activity on this thread" (see {@code ExtensionApiController#appendLinkedinChatHistory}'s
     * touchLastMessage call), though only a truly new "them" row is worth CV-intent classification, since
     * a promoted row is always the candidate's own already-classified-as-"me" message.
     */
    public List<LinkedinChatMessage> appendNew(String threadId, List<Map<String, String>> messages) {
        synchronized (lockFor(threadId)) {
            return transactionTemplate.execute(status -> appendNewInTransaction(threadId, messages));
        }
    }

    private List<LinkedinChatMessage> appendNewInTransaction(String threadId, List<Map<String, String>> messages) {
        List<LinkedinChatMessage> existingRows = repository.findByThreadIdOrderByPositionAsc(threadId);
        List<LinkedinChatMessage> appended = new ArrayList<>();
        if (existingRows.isEmpty()) {
            for (int i = 0; i < messages.size(); i++) {
                Map<String, String> m = messages.get(i);
                appended.add(repository.save(new LinkedinChatMessage(threadId, i, m.getOrDefault("sender", ""), m.getOrDefault("text", ""))));
            }
            return appended;
        }

        // Check if any existing draft row needs to be promoted to SENT
        for (LinkedinChatMessage row : existingRows) {
            if (row.getStatus() == LinkedinMessageStatus.DRAFT) {
                for (Map<String, String> m : messages) {
                    if (row.getSender().equals(m.getOrDefault("sender", "")) &&
                            (row.getText().trim().equals(m.getOrDefault("text", "").trim()) || m.getOrDefault("text", "").contains(row.getText().trim()))) {
                        row.confirmSent(m.getOrDefault("text", row.getText()));
                        appended.add(row);
                        break;
                    }
                }
            }
        }

        // Find the point where new messages begin by finding the last known existing row in messages
        int matchIndexInMessages = -1;
        for (int e = existingRows.size() - 1; e >= 0; e--) {
            LinkedinChatMessage row = existingRows.get(e);
            for (int i = messages.size() - 1; i >= 0; i--) {
                Map<String, String> m = messages.get(i);
                if (row.getSender().equals(m.getOrDefault("sender", "")) &&
                        row.getText().trim().equals(m.getOrDefault("text", "").trim())) {
                    matchIndexInMessages = i;
                    break;
                }
            }
            if (matchIndexInMessages >= 0) break;
        }

        int nextPosition = existingRows.size();
        int startIndexToAppend = (matchIndexInMessages >= 0) ? (matchIndexInMessages + 1) : 0;
        if (matchIndexInMessages < 0) {
            // Fallback: skip any leading messages that already exist in database
            for (int i = 0; i < messages.size(); i++) {
                Map<String, String> m = messages.get(i);
                boolean alreadyExists = existingRows.stream().anyMatch(r ->
                        r.getSender().equals(m.getOrDefault("sender", "")) &&
                        r.getText().trim().equals(m.getOrDefault("text", "").trim()));
                if (!alreadyExists) {
                    startIndexToAppend = i;
                    break;
                }
                startIndexToAppend = i + 1;
            }
        }

        for (int i = startIndexToAppend; i < messages.size(); i++) {
            Map<String, String> m = messages.get(i);
            appended.add(repository.save(new LinkedinChatMessage(threadId, nextPosition++, m.getOrDefault("sender", ""), m.getOrDefault("text", ""))));
        }
        return appended;
    }

    /** Inserted the instant the model's reply is ready, before it's actually sent — see {@link LinkedinChatMessage#draft}. {@code position} is the next free slot, same as a scraped row would get. */
    public LinkedinChatMessage createDraft(String threadId, String text, Long readyDraftId) {
        synchronized (lockFor(threadId)) {
            return transactionTemplate.execute(status -> {
                int position = (int) repository.countByThreadId(threadId);
                return repository.save(LinkedinChatMessage.draft(threadId, position, text, readyDraftId));
            });
        }
    }

    /**
     * Records a message an external MCP client already had the extension send (see {@code
     * chat_send_message} on {@code com.jobsearcher.mcp.ExtensionMcpConfig}) — unlike {@link #createDraft},
     * there's no drafting phase to record ahead of the send, so this goes straight in as {@link
     * LinkedinMessageStatus#SEND} (the same default a plain scraped row gets). A later scrape of this
     * thread (if any local watch still has it open) will see this row already sitting at the matching
     * position and skip re-inserting it — same trailing-match dedup {@link #appendNew} already does for a
     * promoted draft.
     */
    public LinkedinChatMessage recordSent(String threadId, String text) {
        synchronized (lockFor(threadId)) {
            return transactionTemplate.execute(status -> {
                int position = (int) repository.countByThreadId(threadId);
                return repository.save(new LinkedinChatMessage(threadId, position, "me", text));
            });
        }
    }

    /** The extension confirmed it actually clicked Send for {@link com.jobsearcher.model.LinkedinReadyDraft#getId()} — best-effort, a no-op if this draft never got a transcript row (e.g. the thread was deleted mid-flight). */
    @Transactional
    public void markSent(Long readyDraftId) {
        repository.findByReadyDraftId(readyDraftId).ifPresent(LinkedinChatMessage::markSent);
    }

    /** Best-effort target for {@code LinkedinCvIntentClassifierService} — a no-op if the row is gone (thread history cleared mid-flight). */
    @Transactional
    public void updateCvIntentClassification(String threadId, int position, boolean cvRequested, String jobDescriptionExtract) {
        repository.findByThreadIdAndPosition(threadId, position)
                .ifPresent(row -> row.setCvIntentClassification(cvRequested, jobDescriptionExtract));
    }

    @Transactional(readOnly = true)
    public List<LinkedinChatMessage> findHistory(String threadId) {
        return repository.findByThreadIdOrderByPositionAsc(threadId);
    }

    /** Last actually-sent/scraped (status SEND, never DRAFT) message of a thread — independent of the inbox's volatile unread marker. */
    @Transactional(readOnly = true)
    public java.util.Optional<LinkedinChatMessage> findLastSentMessage(String threadId) {
        return repository.findFirstByThreadIdAndStatusOrderByPositionDesc(threadId, LinkedinMessageStatus.SEND);
    }

    /** Wipes the durable transcript for a thread — called when its {@link com.jobsearcher.model.LinkedinManagedContact} is deleted, see {@link LinkedinManagedContactManager#delete}. */
    @Transactional
    public void deleteHistory(String threadId) {
        repository.deleteByThreadId(threadId);
    }
}
