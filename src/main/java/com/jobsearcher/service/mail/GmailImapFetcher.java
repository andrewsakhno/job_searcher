package com.jobsearcher.service.mail;

import com.jobsearcher.service.mail.GmailImapConnection.Mailbox;
import jakarta.mail.Address;
import jakarta.mail.FetchProfile;
import jakarta.mail.Flags;
import jakarta.mail.Header;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.search.AndTerm;
import org.eclipse.angus.mail.gimap.GmailFolder;
import org.eclipse.angus.mail.gimap.GmailMessage;
import org.eclipse.angus.mail.gimap.GmailMsgIdTerm;
import org.eclipse.angus.mail.gimap.GmailRawSearchTerm;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Gmail implementation of {@link AbstractMailFetcher} over IMAP (app-password login, see
 * {@link GmailImapConnection}). Searches "All Mail" with Gmail's own query syntax via {@code X-GM-RAW}, so the
 * same {@code -in:sent -in:chat} / {@code after:} filters as the old REST client apply, and returns
 * {@code X-GM-MSGID} as hex — identical to the REST ids already stored in the DB.
 *
 * <p>IMAP has no server-side snippet: it is derived from the first characters of the text body, which means
 * {@link #fetchMetadata} also downloads the text part (never attachments).
 */
@Service
public class GmailImapFetcher extends AbstractMailFetcher implements MailboxReader {

    private static final Logger log = LoggerFactory.getLogger(GmailImapFetcher.class);

    static final String RECEIVED_QUERY = "-in:sent -in:chat";
    private static final String AFTER_OPERATOR = "after:";
    /** Gmail's {@code after:} search operator expects {@code YYYY/MM/DD}. */
    private static final DateTimeFormatter GMAIL_DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd");
    static final int PAGE_SIZE = 100;
    static final int SNIPPET_LENGTH = 200;
    private static final String WHITESPACE = "\\s+";
    private static final String IN_OPERATOR = "in:";
    private static final String UNREAD_OPERATOR = "is:unread";
    private static final String LABEL_SPACE = "-";

    private final GmailImapConnection connection;
    private final MimeTextExtractor textExtractor;

    public GmailImapFetcher(GmailImapConnection connection, MimeTextExtractor textExtractor) {
        this.connection = connection;
        this.textExtractor = textExtractor;
    }

    @Override
    public List<String> listMessageIds(Long userId, LocalDate afterDate, int maxMessages) {
        String query = afterDate == null ? RECEIVED_QUERY
                : AFTER_OPERATOR + afterDate.format(GMAIL_DATE) + " " + RECEIVED_QUERY;
        return listNewest(userId, query, maxMessages);
    }

    @Override
    public List<String> listMessageIds(Long userId, int maxMessages) {
        return listNewest(userId, RECEIVED_QUERY, maxMessages);
    }

    /**
     * Pages newest → oldest. The cursor is the UID of the oldest message of the previous page; the next page
     * holds the matches with a lower sequence number than that message, so mail arriving mid-walk never
     * shifts the window (it can only reappear as an already-known id, which the caller dedups).
     */
    @Override
    public MessagePage listInboxPage(Long userId, String pageToken) {
        return imap(userId, folder -> {
            Message[] found = search(folder, RECEIVED_QUERY);
            int end = found.length;
            if (pageToken != null && !pageToken.isBlank()) {
                int boundarySeq = boundarySequence(folder, Long.parseLong(pageToken));
                end = countBelow(found, boundarySeq);
            }
            if (end == 0) return new MessagePage(List.of(), null);
            int start = Math.max(0, end - PAGE_SIZE);
            Message[] page = Arrays.copyOfRange(found, start, end);
            String next = start > 0 ? String.valueOf(folder.getUID(page[0])) : null;
            return new MessagePage(hexIdsNewestFirst(folder, page), next);
        });
    }

    @Override
    public MailMessage fetch(Long userId, String id) {
        return fetchParsed(userId, id, true);
    }

    @Override
    public MailMessage fetchMetadata(Long userId, String id) {
        return fetchParsed(userId, id, false);
    }

    /** Gmail search over All Mail scoped by {@code in:<folder>}; paged by offset from the newest match. */
    @Override
    public MailSummaryPage list(Long userId, MailQuery query) {
        return imap(userId, folder -> {
            Message[] found = search(folder, browseQuery(query));
            int end = Math.max(0, found.length - (query.page() - 1) * query.limit());
            int start = Math.max(0, end - query.limit());
            Message[] page = Arrays.copyOfRange(found, start, end);
            folder.fetch(page, summaryProfile());
            List<MailSummary> summaries = new ArrayList<>(page.length);
            for (int i = page.length - 1; i >= 0; i--) summaries.add(summarize((GmailMessage) page[i]));
            return new MailSummaryPage(summaries, found.length, start > 0);
        });
    }

    @Override
    public Optional<MailDetails> read(Long userId, String folderName, String id) {
        long msgId = parseHexId(id);
        return imap(userId, folder -> {
            folder.getMessageCount(); // NOOP: lets the long-lived folder see newly arrived mail
            Message[] hits = folder.search(new AndTerm(new GmailMsgIdTerm(msgId),
                    new GmailRawSearchTerm(folderTerm(folderName))));
            if (hits.length == 0) return Optional.empty();
            folder.fetch(hits, summaryProfile());
            return Optional.of(details((GmailMessage) hits[0]));
        });
    }

    static String browseQuery(MailQuery query) {
        StringBuilder q = new StringBuilder(folderTerm(query.folder()));
        if (query.search() != null) q.append(' ').append(query.search());
        if (query.unreadOnly()) q.append(' ').append(UNREAD_OPERATOR);
        return q.toString();
    }

    /** Gmail writes spaces in label names as hyphens in search ({@code in:my-label}). */
    static String folderTerm(String folder) {
        String name = folder == null || folder.isBlank() ? MailboxReader.DEFAULT_FOLDER : folder.trim();
        return IN_OPERATOR + name.replaceAll(WHITESPACE, LABEL_SPACE);
    }

    private static long parseHexId(String id) {
        try {
            return GmailIds.fromHex(id);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("messageId must be a hex Gmail message id: " + id);
        }
    }

    private static FetchProfile summaryProfile() {
        FetchProfile profile = new FetchProfile();
        profile.add(FetchProfile.Item.ENVELOPE);
        profile.add(FetchProfile.Item.FLAGS);
        profile.add(FetchProfile.Item.CONTENT_INFO);
        profile.add(GmailFolder.FetchProfileItem.MSGID);
        profile.add(GmailFolder.FetchProfileItem.THRID);
        return profile;
    }

    private MailSummary summarize(GmailMessage message) throws MessagingException {
        return new MailSummary(GmailIds.toHex(message.getMsgId()), GmailIds.toHex(message.getThrId()),
                firstAddress(message.getFrom()), addresses(message.getRecipients(Message.RecipientType.TO)),
                Objects.requireNonNullElse(message.getSubject(), ""), dateOf(message),
                snippetOf(textExtractor.extract(message)), !message.isSet(Flags.Flag.SEEN),
                !textExtractor.attachments(message).isEmpty());
    }

    private MailDetails details(GmailMessage message) throws MessagingException {
        List<MailHeader> headers = new ArrayList<>();
        Enumeration<Header> all = message.getAllHeaders();
        while (all.hasMoreElements()) {
            Header header = all.nextElement();
            headers.add(new MailHeader(header.getName(), header.getValue()));
        }
        return new MailDetails(summarize(message), addresses(message.getRecipients(Message.RecipientType.CC)),
                addresses(message.getReplyTo()), message.getMessageID(), headers,
                textExtractor.plainText(message), textExtractor.htmlText(message),
                textExtractor.attachments(message));
    }

    private static Instant dateOf(Message message) throws MessagingException {
        Date date = message.getSentDate() != null ? message.getSentDate() : message.getReceivedDate();
        return date == null ? null : date.toInstant();
    }

    private static String firstAddress(Address[] addresses) {
        List<String> all = addresses(addresses);
        return all.isEmpty() ? "" : all.getFirst();
    }

    private static List<String> addresses(Address[] addresses) {
        if (addresses == null) return List.of();
        return Arrays.stream(addresses)
                .map(a -> a instanceof InternetAddress internet ? internet.toUnicodeString() : a.toString())
                .toList();
    }

    private List<String> listNewest(Long userId, String query, int maxMessages) {
        List<String> ids = imap(userId, folder -> {
            Message[] found = search(folder, query);
            if (found.length > maxMessages) {
                log.warn("Gmail scan hit the {}-message cap — older messages are not listed", maxMessages);
            }
            Message[] newest = Arrays.copyOfRange(found, Math.max(0, found.length - maxMessages), found.length);
            return hexIdsNewestFirst(folder, newest);
        });
        log.info("Gmail scan: query='{}' → {} message ids listed", query, ids.size());
        return ids;
    }

    private MailMessage fetchParsed(Long userId, String id, boolean includeBody) {
        try {
            return connection.withFolder(userId, Mailbox.ALL_MAIL, folder -> {
                folder.getMessageCount(); // NOOP: lets the long-lived folder see newly arrived mail
                Message[] hits = folder.search(new GmailMsgIdTerm(GmailIds.fromHex(id)));
                return hits.length == 0 ? null : parse(id, hits[0], includeBody);
            });
        } catch (Exception e) {
            log.debug("Gmail IMAP: failed to fetch/parse message {}: {}", id, e.getMessage());
            return null;
        }
    }

    private MailMessage parse(String id, Message message, boolean includeBody) throws MessagingException {
        String senderEmail = senderEmail(message.getFrom());
        String subject = Objects.requireNonNullElse(message.getSubject(), "");
        String text = textExtractor.extract(message);
        LocalDateTime receivedAt = message.getReceivedDate() == null ? null
                : LocalDateTime.ofInstant(message.getReceivedDate().toInstant(), ZoneId.systemDefault());
        return new MailMessage(id, senderEmail, domainOf(senderEmail), subject, snippetOf(text),
                includeBody ? text : null, receivedAt);
    }

    /** Searches with Gmail syntax; result sorted by sequence number (oldest first). */
    private static Message[] search(IMAPFolder folder, String query) throws MessagingException {
        folder.getMessageCount(); // NOOP: lets the long-lived folder see newly arrived mail
        Message[] found = folder.search(new GmailRawSearchTerm(query));
        Arrays.sort(found, Comparator.comparingInt(Message::getMessageNumber));
        return found;
    }

    /** Sequence number of the cursor message, or — if it was deleted meanwhile — of the oldest message after it. */
    private static int boundarySequence(IMAPFolder folder, long uid) throws MessagingException {
        Message anchor = folder.getMessageByUID(uid);
        if (anchor != null) return anchor.getMessageNumber();
        Message[] newer = folder.getMessagesByUID(uid, UIDFolder.MAXUID);
        return newer.length == 0 ? folder.getMessageCount() + 1 : newer[0].getMessageNumber();
    }

    private static int countBelow(Message[] sortedBySeq, int sequence) {
        int count = 0;
        while (count < sortedBySeq.length && sortedBySeq[count].getMessageNumber() < sequence) count++;
        return count;
    }

    private static List<String> hexIdsNewestFirst(IMAPFolder folder, Message[] oldestFirst) throws MessagingException {
        FetchProfile profile = new FetchProfile();
        profile.add(GmailFolder.FetchProfileItem.MSGID);
        folder.fetch(oldestFirst, profile);
        List<String> ids = new ArrayList<>(oldestFirst.length);
        for (int i = oldestFirst.length - 1; i >= 0; i--) {
            ids.add(GmailIds.toHex(((GmailMessage) oldestFirst[i]).getMsgId()));
        }
        return ids;
    }

    private <T> T imap(Long userId, GmailImapConnection.FolderWork<T> work) {
        try {
            return connection.withFolder(userId, Mailbox.ALL_MAIL, work);
        } catch (MessagingException e) {
            throw new IllegalStateException("Gmail IMAP request failed: " + e.getMessage(), e);
        }
    }

    private static String senderEmail(Address[] from) {
        if (from == null || from.length == 0 || !(from[0] instanceof InternetAddress address)) return "";
        return Objects.requireNonNullElse(address.getAddress(), "").trim().toLowerCase();
    }

    private static String domainOf(String email) {
        int at = email.indexOf('@');
        return at >= 0 && at < email.length() - 1 ? email.substring(at + 1).trim() : "";
    }

    private static String snippetOf(String text) {
        if (text == null) return "";
        String flat = text.replaceAll(WHITESPACE, " ").trim();
        return flat.length() <= SNIPPET_LENGTH ? flat : flat.substring(0, SNIPPET_LENGTH);
    }
}
