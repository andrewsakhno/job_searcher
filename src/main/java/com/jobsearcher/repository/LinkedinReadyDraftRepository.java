package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinReadyDraft;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LinkedinReadyDraftRepository extends JpaRepository<LinkedinReadyDraft, Long> {

    /** Not-yet-sent drafts, oldest first — full current queue sent on every Android sync (small volume, same idiom as {@code emailMatches}). */
    List<LinkedinReadyDraft> findBySentFalseOrderByInsertedAtAsc();

    /** What the extension's poll (fast side-panel loop + the 1-min fallback alarm) is looking for: approved but not yet actually clicked Send. */
    List<LinkedinReadyDraft> findByApprovedForSendTrueAndSentFalse();

    /** Every non-dismissed ready draft ever created (confident=true only — the only kind of row this table has), newest first — backs the Android app's merged LinkedIn Notifications tab. */
    List<LinkedinReadyDraft> findByDismissedFalseOrderByInsertedAtDesc();
}
