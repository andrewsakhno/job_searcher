package com.jobsearcher.service.email;

import com.jobsearcher.manager.UserGmailCredentialsManager;
import com.jobsearcher.model.UserGmailCredentials;
import com.jobsearcher.service.email.MimeMessageFactory.ReplyHeaders;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Sends MIME emails (with attachments) through Gmail SMTP using the user's app password. Gmail files
 * SMTP-sent mail into "Sent" itself, so nothing is appended over IMAP; {@link GmailThreadLocator} supplies
 * reply threading and recovers the Gmail ids SMTP does not return.
 */
@Service
public class GmailSmtpSender {

    static final String PROTOCOL = "smtp";
    static final String HOST = "smtp.gmail.com";
    static final int PORT = 587;
    private static final String PROP_PREFIX = "mail." + PROTOCOL + ".";
    private static final String REPLY_PREFIX = "Re: ";
    private static final Pattern HAS_REPLY_PREFIX = Pattern.compile("(?i)^\\s*re:");

    private final UserGmailCredentialsManager credentialsManager;
    private final MimeMessageFactory mimeFactory;
    private final GmailThreadLocator threadLocator;
    private final int timeoutMillis;

    public GmailSmtpSender(UserGmailCredentialsManager credentialsManager, MimeMessageFactory mimeFactory,
                           GmailThreadLocator threadLocator,
                           @Value("${email.gmail.timeout-millis:30000}") int timeoutMillis) {
        this.credentialsManager = credentialsManager;
        this.mimeFactory = mimeFactory;
        this.threadLocator = threadLocator;
        this.timeoutMillis = timeoutMillis;
    }

    /** Sends the message; with a {@code threadId} it is sent as a reply inside that Gmail thread. */
    public SentMessage send(Long userId, List<String> to, String subject, String bodyHtmlOrText,
                            List<File> attachments, String threadId) throws MessagingException {
        UserGmailCredentials credentials = credentialsManager.findComplete(userId)
                .orElseThrow(() -> new IllegalStateException("Gmail is not connected: save the address and app password first"));
        boolean reply = threadId != null && !threadId.isBlank();
        ReplyHeaders replyHeaders = reply ? threadLocator.replyHeadersFor(userId, threadId)
                .orElseThrow(() -> new IllegalArgumentException("Gmail thread not found: " + threadId)) : null;
        List<String> recipients = !to.isEmpty() ? to
                : replyHeaders != null && replyHeaders.replyAddress() != null ? List.of(replyHeaders.replyAddress())
                : List.<String>of();
        if (recipients.isEmpty()) throw new IllegalArgumentException("to is required (the original message has no Reply-To/From to default to)");
        String finalSubject = reply && !HAS_REPLY_PREFIX.matcher(subject).find() ? REPLY_PREFIX + subject : subject;

        MimeMessage message = mimeFactory.build(credentials.getEmail(), recipients, finalSubject, bodyHtmlOrText,
                attachments, replyHeaders);
        String rfcMessageId = message.getMessageID();
        try (Transport transport = newSession().getTransport(PROTOCOL)) {
            transport.connect(HOST, PORT, credentials.getEmail(), credentials.getAppPassword());
            transport.sendMessage(message, message.getAllRecipients());
        }
        return threadLocator.findSent(userId, rfcMessageId)
                .orElseGet(() -> new SentMessage(rfcMessageId, reply ? threadId : null));
    }

    private Session newSession() {
        Properties props = new Properties();
        props.put(PROP_PREFIX + "auth", "true");
        props.put(PROP_PREFIX + "starttls.enable", "true");
        props.put(PROP_PREFIX + "starttls.required", "true");
        props.put(PROP_PREFIX + "connectiontimeout", String.valueOf(timeoutMillis));
        props.put(PROP_PREFIX + "timeout", String.valueOf(timeoutMillis));
        props.put(PROP_PREFIX + "writetimeout", String.valueOf(timeoutMillis));
        return Session.getInstance(props);
    }
}
