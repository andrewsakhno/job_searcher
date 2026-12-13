package com.jobsearcher.service.mail;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Provider-agnostic base for a thin mail client — lists and fetches messages and returns parsed
 * {@link MailMessage} DTOs. Nothing more: no matching, classification, or persistence (that lives in
 * {@code ApplicationEmailMatchService}). Concrete subclasses (e.g. {@code GmailImapFetcher}) resolve the
 * user's mailbox login themselves; callers only pass the owning user id. Message ids are stable,
 * provider-native strings (for Gmail: the hex {@code X-GM-MSGID}).
 */
public abstract class AbstractMailFetcher {

    /**
     * A single parsed mail message — everything {@code ApplicationEmailMatchService} needs to match
     * and later classify it. {@code bodyText} is null when it was not fetched or MIME body extraction failed
     * (the caller falls back to {@code snippet}).
     */
    public record MailMessage(String id, String senderEmail, String senderDomain, String subject,
                              String snippet, String bodyText, LocalDateTime receivedAt) {}

    /** One page of listed ids (newest first) + the opaque cursor for the next page (null when this was the last page). */
    public record MessagePage(List<String> ids, String nextPageToken) {}

    /**
     * Lists received (non-sent, non-chat) message ids since {@code afterDate}, newest first, hard-capped at
     * {@code maxMessages}. Only lists ids; the caller invokes {@link #fetch} separately for unseen ones.
     */
    public abstract List<String> listMessageIds(Long userId, LocalDate afterDate, int maxMessages);

    /** Undated variant of {@link #listMessageIds(Long, LocalDate, int)}: the most recent ids, newest first. */
    public abstract List<String> listMessageIds(Long userId, int maxMessages);

    /**
     * Lists exactly ONE page of received message ids (newest first), continuing after {@code pageToken} when
     * non-null, so a background worker can walk the whole mailbox across many separate calls.
     */
    public abstract MessagePage listInboxPage(Long userId, String pageToken);

    /** Fetches one message's headers + a short snippet; {@link MailMessage#bodyText()} is always null. Null (logged) on failure. */
    public abstract MailMessage fetchMetadata(Long userId, String id);

    /** Fetches one full message and parses it (headers, snippet, body); returns null (logged) if the fetch/parse fails. */
    public abstract MailMessage fetch(Long userId, String id);
}
