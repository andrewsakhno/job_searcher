package com.jobsearcher.service.mail;

import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeUtility;
import jakarta.mail.internet.ParseException;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pulls a readable plain-text body out of a MIME message: prefers {@code text/plain}, falls back to a
 * tag-stripped {@code text/html}, skips attachments. Best-effort — returns null instead of throwing.
 */
@Component
public class MimeTextExtractor {

    private static final Logger log = LoggerFactory.getLogger(MimeTextExtractor.class);

    private static final String MIME_PLAIN = "text/plain";
    private static final String MIME_HTML = "text/html";
    private static final String MIME_MULTIPART = "multipart/*";

    public String extract(Part message) {
        String plain = plainText(message);
        if (plain != null && !plain.isBlank()) return plain;
        String html = htmlText(message);
        if (html != null && !html.isBlank()) return Jsoup.parse(html).text();
        return null;
    }

    /** The first non-attachment {@code text/plain} part, or null. */
    public String plainText(Part message) {
        return findSafely(message, MIME_PLAIN);
    }

    /** The first non-attachment {@code text/html} part as raw markup, or null. */
    public String htmlText(Part message) {
        return findSafely(message, MIME_HTML);
    }

    /** Metadata of every leaf part that is an attachment (explicit disposition or a file name); empty on failure. */
    public List<MailAttachment> attachments(Part message) {
        List<MailAttachment> found = new ArrayList<>();
        try {
            collectAttachments(message, found);
        } catch (Exception e) {
            log.debug("Mail attachment listing failed: {}", e.getMessage());
        }
        return found;
    }

    private String findSafely(Part message, String mimeType) {
        try {
            return find(message, mimeType);
        } catch (Exception e) {
            log.debug("Mail body extraction failed: {}", e.getMessage());
            return null;
        }
    }

    private void collectAttachments(Part part, List<MailAttachment> out) throws MessagingException, IOException {
        if (part.isMimeType(MIME_MULTIPART)) {
            if (part.getContent() instanceof Multipart multipart) {
                for (int i = 0; i < multipart.getCount(); i++) collectAttachments(multipart.getBodyPart(i), out);
            }
            return;
        }
        String fileName = part.getFileName();
        if (!Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) && fileName == null) return;
        out.add(new MailAttachment(decode(fileName), baseType(part.getContentType()), part.getSize()));
    }

    private static String decode(String text) {
        if (text == null) return null;
        try {
            return MimeUtility.decodeText(text);
        } catch (UnsupportedEncodingException e) {
            return text;
        }
    }

    private static String baseType(String contentType) {
        if (contentType == null) return null;
        try {
            return new ContentType(contentType).getBaseType().toLowerCase(Locale.ROOT);
        } catch (ParseException e) {
            return contentType;
        }
    }

    private String find(Part part, String mimeType) throws MessagingException, IOException {
        if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())) return null;
        if (part.isMimeType(mimeType)) {
            return part.getContent() instanceof String text ? text : null;
        }
        if (part.isMimeType(MIME_MULTIPART) && part.getContent() instanceof Multipart multipart) {
            for (int i = 0; i < multipart.getCount(); i++) {
                String found = find(multipart.getBodyPart(i), mimeType);
                if (found != null) return found;
            }
        }
        return null;
    }
}
