package com.jobsearcher.service.email;

import com.jobsearcher.service.email.MimeMessageFactory.ReplyHeaders;
import com.jobsearcher.service.mail.GmailIds;
import com.jobsearcher.service.mail.GmailImapConnection;
import com.jobsearcher.service.mail.GmailImapConnection.Mailbox;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import org.eclipse.angus.mail.gimap.GmailMessage;
import org.eclipse.angus.mail.gimap.GmailRawSearchTerm;
import org.eclipse.angus.mail.gimap.GmailThrIdTerm;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Optional;

/**
 * IMAP lookups that give SMTP sending Gmail semantics (SRP: thread/identity resolution only): the reply headers
 * that make a message join an existing Gmail thread, and the Gmail ids of a message just sent over SMTP
 * (SMTP itself returns none, so it is found in "Sent" by its RFC {@code Message-ID}).
 */
@Component
public class GmailThreadLocator {

    private static final Logger log = LoggerFactory.getLogger(GmailThreadLocator.class);

    private static final String HEADER_MESSAGE_ID = "Message-ID";
    private static final String RFC_MSGID_OPERATOR = "rfc822msgid:";
    private static final String ANGLE_BRACKETS = "[<>]";
    private static final String REFERENCES_SEPARATOR = " ";

    private final GmailImapConnection connection;
    private final int sentLookupAttempts;
    private final long sentLookupDelayMillis;

    public GmailThreadLocator(GmailImapConnection connection,
                              @Value("${email.gmail.sent-lookup-attempts:5}") int sentLookupAttempts,
                              @Value("${email.gmail.sent-lookup-delay-millis:1000}") long sentLookupDelayMillis) {
        this.connection = connection;
        this.sentLookupAttempts = sentLookupAttempts;
        this.sentLookupDelayMillis = sentLookupDelayMillis;
    }

    /** Headers for replying to the newest message of Gmail thread {@code threadHexId}; empty if the thread is unknown. */
    public Optional<ReplyHeaders> replyHeadersFor(Long userId, String threadHexId) throws MessagingException {
        return connection.withFolder(userId, Mailbox.ALL_MAIL, folder -> {
            folder.getMessageCount();
            Message[] hits = folder.search(new GmailThrIdTerm(GmailIds.fromHex(threadHexId)));
            Optional<Message> newest = Arrays.stream(hits).max(Comparator.comparingInt(Message::getMessageNumber));
            if (newest.isEmpty()) return Optional.<ReplyHeaders>empty();
            String messageId = firstHeader(newest.get(), HEADER_MESSAGE_ID);
            if (messageId == null) return Optional.<ReplyHeaders>empty();
            String previous = firstHeader(newest.get(), MimeMessageFactory.HEADER_REFERENCES);
            String references = previous == null ? messageId : previous + REFERENCES_SEPARATOR + messageId;
            return Optional.of(new ReplyHeaders(messageId, references, replyAddressOf(newest.get())));
        });
    }

    /** Polls "Sent" until Gmail has indexed the SMTP-sent message, then returns its Gmail ids. */
    public Optional<SentMessage> findSent(Long userId, String rfcMessageId) {
        String query = RFC_MSGID_OPERATOR + rfcMessageId.replaceAll(ANGLE_BRACKETS, "");
        for (int attempt = 1; attempt <= sentLookupAttempts; attempt++) {
            try {
                Optional<SentMessage> found = connection.withFolder(userId, Mailbox.SENT, folder -> {
                    folder.getMessageCount();
                    Message[] hits = folder.search(new GmailRawSearchTerm(query));
                    if (hits.length == 0) return Optional.<SentMessage>empty();
                    GmailMessage sent = (GmailMessage) hits[0];
                    return Optional.of(new SentMessage(GmailIds.toHex(sent.getMsgId()), GmailIds.toHex(sent.getThrId())));
                });
                if (found.isPresent()) return found;
                Thread.sleep(sentLookupDelayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (MessagingException e) {
                log.debug("Gmail IMAP: sent-message lookup failed: {}", e.getMessage());
            }
        }
        log.warn("Gmail IMAP: sent message {} not found in Sent after {} attempts", rfcMessageId, sentLookupAttempts);
        return Optional.empty();
    }

    /** The original's Reply-To (what automated senders such as SmartRecruiters set), falling back to From. */
    private static String replyAddressOf(Message message) throws MessagingException {
        jakarta.mail.Address[] replyTo = message.getReplyTo();
        if (replyTo == null || replyTo.length == 0) return null;
        return Arrays.stream(replyTo).map(jakarta.mail.Address::toString).collect(java.util.stream.Collectors.joining(","));
    }

    private static String firstHeader(Message message, String name) throws MessagingException {
        String[] values = message.getHeader(name);
        return values == null || values.length == 0 ? null : values[0];
    }
}
