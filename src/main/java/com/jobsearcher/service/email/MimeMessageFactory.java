package com.jobsearcher.service.email;

import jakarta.activation.DataHandler;
import jakarta.activation.FileDataSource;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/** Builds a multipart MIME email (body + file attachments, optional reply headers) ready for SMTP. */
@Component
public class MimeMessageFactory {

    private static final Pattern HTML_BODY = Pattern.compile("(?is)^\\s*(<!doctype html|<html|<body|<p[ >]|<div[ >]|<br)");
    private static final String SUBTYPE_HTML = "html";
    private static final String SUBTYPE_PLAIN = "plain";
    private static final String SUBTYPE_MIXED = "mixed";
    private static final String UTF8 = StandardCharsets.UTF_8.name();
    static final String HEADER_IN_REPLY_TO = "In-Reply-To";
    static final String HEADER_REFERENCES = "References";

    /**
     * Threading headers of the message being replied to; {@code references} is the full chain to send and
     * {@code replyAddress} is where the original asked replies to go (its Reply-To, else its From), may be null.
     */
    public record ReplyHeaders(String inReplyTo, String references, String replyAddress) {
        public ReplyHeaders(String inReplyTo, String references) {
            this(inReplyTo, references, null);
        }
    }

    private final Session session = Session.getInstance(new Properties());

    public MimeMessage build(String from, List<String> to, String subject, String body, List<File> attachments,
                             ReplyHeaders reply) throws MessagingException {
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(from));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(String.join(",", to)));
        message.setSubject(subject, UTF8);
        if (reply != null) {
            message.setHeader(HEADER_IN_REPLY_TO, reply.inReplyTo());
            message.setHeader(HEADER_REFERENCES, reply.references());
        }

        MimeMultipart mixed = new MimeMultipart(SUBTYPE_MIXED);
        MimeBodyPart text = new MimeBodyPart();
        text.setText(body, UTF8, HTML_BODY.matcher(body).find() ? SUBTYPE_HTML : SUBTYPE_PLAIN);
        mixed.addBodyPart(text);
        for (File file : attachments) {
            MimeBodyPart part = new MimeBodyPart();
            part.setDataHandler(new DataHandler(new FileDataSource(file)));
            part.setFileName(file.getName());
            part.setDisposition(MimeBodyPart.ATTACHMENT);
            mixed.addBodyPart(part);
        }
        message.setContent(mixed);
        message.saveChanges();
        return message;
    }
}
