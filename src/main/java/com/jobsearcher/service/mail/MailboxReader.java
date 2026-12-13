package com.jobsearcher.service.mail;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Read-only browsing of a user's mailbox (list a folder page, open one message). Kept separate from
 * {@link AbstractMailFetcher}, which serves the application-matching pipeline, so each client depends only on
 * the operations it uses. Ids are provider-native and stable (for Gmail: hex {@code X-GM-MSGID}/{@code X-GM-THRID}).
 */
public interface MailboxReader {

    String DEFAULT_FOLDER = "INBOX";

    /** One page request; {@code page} is 1-based, newest messages first. {@code search} uses the provider's syntax. */
    record MailQuery(String folder, String search, boolean unreadOnly, int limit, int page) {
        public static final int DEFAULT_LIMIT = 20;
        public static final int MAX_LIMIT = 100;
        public static final int FIRST_PAGE = 1;

        public MailQuery {
            folder = folder == null || folder.isBlank() ? DEFAULT_FOLDER : folder.trim();
            search = search == null || search.isBlank() ? null : search.trim();
            limit = Math.clamp(limit, 1, MAX_LIMIT);
            page = Math.max(FIRST_PAGE, page);
        }
    }

    record MailSummary(String id, String threadId, String from, List<String> to, String subject, Instant date,
                       String snippet, boolean unread, boolean hasAttachments) {}

    record MailSummaryPage(List<MailSummary> messages, int total, boolean hasMore) {}

    record MailHeader(String name, String value) {}

    /** A full message: summary fields, extra address headers, raw headers, both body variants and attachment metadata. */
    record MailDetails(MailSummary summary, List<String> cc, List<String> replyTo, String messageIdHeader,
                       List<MailHeader> headers, String textBody, String htmlBody, List<MailAttachment> attachments) {}

    MailSummaryPage list(Long userId, MailQuery query);

    /** Empty when no message with {@code id} is in {@code folder}. */
    Optional<MailDetails> read(Long userId, String folder, String id);
}
