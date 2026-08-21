package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinReadyDraft;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LinkedinReadyDraftRepository extends JpaRepository<LinkedinReadyDraft, Long> {

    /** Not-yet-sent drafts, oldest first — full current queue sent on every Android sync (small volume, same idiom as {@code emailMatches}). */
    List<LinkedinReadyDraft> findBySentFalseOrderByInsertedAtAsc();

    /** Most recent still-outstanding (not sent) draft or question for a thread, if any — the durable, server-side guard against drafting a second reply while an earlier one for the same contact is still unresolved. */
    Optional<LinkedinReadyDraft> findFirstByThreadIdAndSentFalseOrderByInsertedAtDesc(String threadId);

    /** What the extension's poll (fast side-panel loop + the 1-min fallback alarm) is looking for: approved but not yet actually clicked Send. Excludes a cancelled draft — the candidate's "don't send this" instruction always wins over an earlier approval. */
    List<LinkedinReadyDraft> findByApprovedForSendTrueAndSentFalseAndCancelledFalse();

    /** Every non-dismissed ready draft ever created (confident=true only — the only kind of row this table has), newest first — backs the Android app's merged LinkedIn Notifications tab. */
    List<LinkedinReadyDraft> findByDismissedFalseOrderByInsertedAtDesc();

    /** Still-unsent drafts the candidate has cancelled — what {@code background.js#processLinkedinAutoSend} polls each tick to catch a draft it already auto-inserted locally before the cancel happened. */
    List<LinkedinReadyDraft> findByCancelledTrueAndSentFalse();
}
