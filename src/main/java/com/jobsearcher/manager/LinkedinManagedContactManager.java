package com.jobsearcher.manager;

import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.LinkedinManagedContact;
import com.jobsearcher.repository.LinkedinManagedContactRepository;
import com.jobsearcher.service.LinkedinChatReplyService;
import com.jobsearcher.web.ExtensionApiController;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Owns {@link LinkedinManagedContact} — the permanent "this thread continues without the Start
 * button" list plus its {@code inService} presence flag. See the entity javadoc for the full flow.
 */
@Component
public class LinkedinManagedContactManager {

    private final LinkedinManagedContactRepository repository;
    private final JsPropertyManager jsPropertyManager;

    public LinkedinManagedContactManager(LinkedinManagedContactRepository repository, JsPropertyManager jsPropertyManager) {
        this.repository = repository;
        this.jsPropertyManager = jsPropertyManager;
    }

    /**
     * The row must exist AND still be "fresh" — its {@code lastMessageAt} within
     * {@code linkedin_managed_stale_hours} of now. A thread that's gone stale is never deleted from
     * {@code linkedin_managed_contacts} (history/audit is permanent), but this gate flips back to
     * {@code false} for it, which is what hides the Start button for and re-arms
     * {@code background.js#checkManagedContinuation} on — clicking Start again calls {@link #markManaged},
     * which resets the clock.
     */
    @Transactional(readOnly = true)
    public boolean isManaged(String threadId) {
        if (threadId == null) return false;
        return repository.findByThreadId(threadId).filter(this::isFresh).isPresent();
    }

    private boolean isFresh(LinkedinManagedContact contact) {
        LocalDateTime lastMessageAt = contact.getLastMessageAt() != null ? contact.getLastMessageAt() : contact.getCreatedAt();
        if (lastMessageAt == null) return true;
        int staleHours = jsPropertyManager.findById(LinkedinChatReplyService.MANAGED_STALE_HOURS_KEY)
                .map(JsProperty::getValue)
                .map(v -> { try { return Integer.parseInt(v.trim()); } catch (Exception e) { return null; } })
                .filter(h -> h != null && h > 0)
                .orElse(LinkedinChatReplyService.DEFAULT_MANAGED_STALE_HOURS);
        return lastMessageAt.isAfter(LocalDateTime.now().minusHours(staleHours));
    }

    /**
     * The contact name captured at the first Start click for this thread, if any — used as a fallback
     * when a later {@link com.jobsearcher.service.LinkedinChatReplyService} call can't re-scrape a name
     * from the page itself (e.g. {@code activeLinkedInConversationName()} finds no highlighted row and
     * no thread-panel header, both best-effort DOM lookups that can legitimately come back empty).
     */
    @Transactional(readOnly = true)
    public Optional<String> findContactName(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return Optional.empty();
        }
        return repository.findByThreadId(threadId)
                .map(LinkedinManagedContact::getContactName)
                .filter(name -> name != null && !name.isBlank());
    }

    /**
     * Idempotent — a contact is added once (first Start click) and never removed; a later call for the
     * same threadId only backfills a still-blank contactName/threadUrl, never resets those. It DOES always
     * bump {@code lastMessageAt} to now, though: a Start click is itself fresh engagement, and is exactly
     * how a stale (past {@code linkedin_managed_stale_hours}) contact gets re-armed for auto-continuation.
     */
    @Transactional
    public LinkedinManagedContact markManaged(String threadId, String threadUrl, String contactName) {
        LinkedinManagedContact contact = repository.findByThreadId(threadId)
                .orElseGet(() -> repository.save(new LinkedinManagedContact(threadId, threadUrl, contactName)));
        if (contactName != null && !contactName.isBlank() && (contact.getContactName() == null || contact.getContactName().isBlank())) {
            contact.setContactName(contactName);
        }
        if (threadUrl != null && !threadUrl.isBlank()) {
            contact.setThreadUrl(threadUrl);
        }
        contact.setLastMessageAt(LocalDateTime.now());
        return contact;
    }

    /**
     * A genuinely new message (either side) was just appended to this thread's durable history — see
     * {@link ExtensionApiController#appendLinkedinChatHistory}, the single choke point both
     * {@code sidepanel.js#startLinkedinAutoReply} and {@code background.js#checkManagedContinuation} post
     * scrapes through. No-op for a thread that isn't managed (or already gone stale — a stale contact only
     * comes back via an explicit {@link #markManaged} Start click, not passively via new messages arriving
     * unattended).
     */
    @Transactional
    public void touchLastMessage(String threadId) {
        repository.findByThreadId(threadId).ifPresent(contact -> contact.setLastMessageAt(LocalDateTime.now()));
    }

    /** Presence heartbeat from the extension (background.js tracking the focused browser window) — a no-op for a thread that isn't managed, since there's nothing to monitor yet. */
    @Transactional
    public void setInService(String threadId, boolean inService) {
        repository.findByThreadId(threadId).ifPresent(contact -> {
            contact.setInService(inService);
            if (inService) contact.setLastSeenAt(LocalDateTime.now());
        });
    }

    /** Every managed contact, most recently active first — backs the Profile page's LinkedIn Agent chat view. */
    @Transactional(readOnly = true)
    public List<LinkedinManagedContact> findAll() {
        return repository.findAllByOrderByLastMessageAtDesc();
    }

    @Transactional(readOnly = true)
    public Optional<LinkedinManagedContact> findByThreadId(String threadId) {
        return repository.findByThreadId(threadId);
    }

    /**
     * Removes a contact from the managed list entirely — unlike the rest of this class, this IS a hard
     * delete (candidate-initiated, from the Profile page's chat view), not a staleness flip. Callers must
     * also wipe {@link com.jobsearcher.model.LinkedinChatMessage} history for the same threadId, see
     * {@code ExtensionApiController#deleteManagedContact}.
     */
    @Transactional
    public void delete(String threadId) {
        repository.findByThreadId(threadId).ifPresent(repository::delete);
    }

    /** Writes the candidate-visible summary field verbatim — used both by a completed {@code LinkedinContactSummaryService} generation and by the candidate's own manual edit of that field. */
    @Transactional
    public void saveSummary(String threadId, String summaryText) {
        repository.findByThreadId(threadId).ifPresent(contact -> contact.setSummaryText(summaryText));
    }

    /** Clears the stored summary so the pill's summarize widget goes back to its button state. */
    @Transactional
    public void clearSummary(String threadId) {
        repository.findByThreadId(threadId).ifPresent(contact -> contact.setSummaryText(null));
    }
}
