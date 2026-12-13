package com.jobsearcher.mcp;

import com.jobsearcher.manager.SentEmailManager;
import com.jobsearcher.model.SentEmail;
import com.jobsearcher.manager.UserManager;
import com.jobsearcher.service.email.GmailSmtpSender;
import com.jobsearcher.service.email.SentMessage;
import com.jobsearcher.service.mail.MailboxReader;
import com.jobsearcher.service.mail.MailboxReader.MailDetails;
import com.jobsearcher.service.mail.MailboxReader.MailQuery;
import com.jobsearcher.service.mail.MailboxReader.MailSummary;
import com.jobsearcher.service.mail.MailboxReader.MailSummaryPage;
import io.modelcontextprotocol.server.McpServerFeatures;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.jobsearcher.mcp.McpToolSpecs.bool;
import static com.jobsearcher.mcp.McpToolSpecs.integer;
import static com.jobsearcher.mcp.McpToolSpecs.spec;
import static com.jobsearcher.mcp.McpToolSpecs.str;

/**
 * MCP email tools: {@code email_send_message} (SMTP send with attachments), {@code email_list_messages} and
 * {@code email_read_message} (read-only IMAP browsing via {@link MailboxReader}).
 */
@Component
public class EmailMcpTools {

    private static final String ARG_TO = "to";
    private static final String ARG_SUBJECT = "subject";
    private static final String ARG_BODY = "body";
    private static final String ARG_ATTACHMENTS = "attachments";
    private static final String ARG_THREAD_ID = "threadId";
    private static final String ARG_FOLDER = "folder";
    private static final String ARG_QUERY = "query";
    private static final String ARG_UNREAD_ONLY = "unreadOnly";
    private static final String ARG_LIMIT = "limit";
    private static final String ARG_PAGE = "page";
    private static final String ARG_MESSAGE_ID = "messageId";
    private static final String ARG_INCLUDE_ALL_HEADERS = "includeAllHeaders";
    private static final String FIELD_SNIPPET = "snippet";
    private static final String FIELD_HAS_ATTACHMENTS = "hasAttachments";
    private static final String LIST_SEPARATOR = ", ";

    private final GmailSmtpSender gmail;
    private final MailboxReader mailbox;
    private final UserManager userManager;
    private final SentEmailManager sentEmails;
    private final HostPathResolver pathResolver;

    public EmailMcpTools(GmailSmtpSender gmail, MailboxReader mailbox, UserManager userManager,
                         SentEmailManager sentEmails, HostPathResolver pathResolver) {
        this.userManager = userManager;
        this.gmail = gmail;
        this.mailbox = mailbox;
        this.sentEmails = sentEmails;
        this.pathResolver = pathResolver;
    }

    public List<McpServerFeatures.SyncToolSpecification> all() {
        return List.of(sendTool(), listTool(), readTool());
    }

    private McpServerFeatures.SyncToolSpecification listTool() {
        return spec("email_list_messages",
                "Lists messages of the connected Gmail account over IMAP, newest first, without marking them read. "
                        + "Returns {folder, page, limit, total, hasMore, messages:[{id, threadId, from, to, subject, date, snippet, isUnread, hasAttachments}]}. "
                        + "`folder` is a Gmail system folder or label (INBOX, sent, starred, important, or a user label; default INBOX; spam/trash are not searchable). "
                        + "`query` uses Gmail search syntax (e.g. `from:hr@acme.com after:2026/11/01 has:attachment`). "
                        + "`limit` 1-" + MailQuery.MAX_LIMIT + " (default " + MailQuery.DEFAULT_LIMIT + "), `page` is 1-based. "
                        + "Pass an `id` to email_read_message for the full content.",
                Map.of(ARG_FOLDER, Map.of("type", "string"),
                        ARG_QUERY, Map.of("type", "string"),
                        ARG_UNREAD_ONLY, Map.of("type", "boolean"),
                        ARG_LIMIT, Map.of("type", "integer", "minimum", 1, "maximum", MailQuery.MAX_LIMIT),
                        ARG_PAGE, Map.of("type", "integer", "minimum", MailQuery.FIRST_PAGE)),
                List.of(),
                this::list);
    }

    private McpServerFeatures.SyncToolSpecification readTool() {
        return spec("email_read_message",
                "Reads one message of the connected Gmail account over IMAP without marking it read. Returns "
                        + "{id, threadId, from, to, cc, replyTo, subject, date, messageIdHeader, isUnread, textBody, htmlBody, attachments:[{fileName, mimeType, sizeBytes}]}; "
                        + "`includeAllHeaders`=true adds the raw `headers` list. `messageId` is the hex id from email_list_messages; "
                        + "`folder` (default INBOX) must contain the message.",
                Map.of(ARG_MESSAGE_ID, Map.of("type", "string"),
                        ARG_FOLDER, Map.of("type", "string"),
                        ARG_INCLUDE_ALL_HEADERS, Map.of("type", "boolean")),
                List.of(ARG_MESSAGE_ID),
                this::read);
    }

    Object list(Map<String, Object> args) {
        MailQuery query = new MailQuery(str(args, ARG_FOLDER), str(args, ARG_QUERY), bool(args, ARG_UNREAD_ONLY, false),
                integer(args, ARG_LIMIT, MailQuery.DEFAULT_LIMIT), integer(args, ARG_PAGE, MailQuery.FIRST_PAGE));
        MailSummaryPage page = mailbox.list(userManager.getDefaultUserId(), query);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put(ARG_FOLDER, query.folder());
        result.put(ARG_PAGE, query.page());
        result.put(ARG_LIMIT, query.limit());
        result.put("total", page.total());
        result.put("hasMore", page.hasMore());
        result.put("messages", page.messages().stream().map(EmailMcpTools::summaryFields).toList());
        return result;
    }

    Object read(Map<String, Object> args) {
        String messageId = str(args, ARG_MESSAGE_ID);
        if (messageId == null) throw new IllegalArgumentException("messageId is required");
        String folder = Objects.requireNonNullElse(str(args, ARG_FOLDER), MailboxReader.DEFAULT_FOLDER);
        MailDetails details = mailbox.read(userManager.getDefaultUserId(), folder, messageId)
                .orElseThrow(() -> new IllegalArgumentException("Message " + messageId + " not found in folder " + folder));

        Map<String, Object> result = summaryFields(details.summary());
        result.remove(FIELD_SNIPPET);
        result.remove(FIELD_HAS_ATTACHMENTS);
        result.put("cc", details.cc());
        result.put("replyTo", details.replyTo());
        result.put("messageIdHeader", details.messageIdHeader());
        result.put("textBody", details.textBody());
        result.put("htmlBody", details.htmlBody());
        result.put("attachments", details.attachments());
        if (bool(args, ARG_INCLUDE_ALL_HEADERS, false)) result.put("headers", details.headers());
        return result;
    }

    private static Map<String, Object> summaryFields(MailSummary summary) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("id", summary.id());
        fields.put("threadId", summary.threadId());
        fields.put("from", summary.from());
        fields.put("to", summary.to());
        fields.put("subject", summary.subject());
        fields.put("date", summary.date() == null ? null : summary.date().toString());
        fields.put(FIELD_SNIPPET, summary.snippet());
        fields.put("isUnread", summary.unread());
        fields.put(FIELD_HAS_ATTACHMENTS, summary.hasAttachments());
        return fields;
    }

    private McpServerFeatures.SyncToolSpecification sendTool() {
        return spec("email_send_message",
                "Sends an email from the connected Gmail account over SMTP, optionally with file attachments, and records it "
                        + "in the job_searcher database. Returns {messageId, threadId}. `to` is one address or an array; "
                        + "`attachments` are absolute file paths (e.g. a CV PDF); `threadId` (hex Gmail thread id) replies within that thread (\"Re: \" is prefixed; In-Reply-To/References are set from the newest message, and `to` may be omitted to answer the original's Reply-To, else its From). "
                        + "An HTML body (starting with an HTML tag) is sent as HTML, anything else as plain text. "
                        + HostPathResolver.OUTPUT_DIR_HINT,
                Map.of(ARG_TO, Map.of("oneOf", List.of(Map.of("type", "string"),
                                Map.of("type", "array", "items", Map.of("type", "string")))),
                        ARG_SUBJECT, Map.of("type", "string"),
                        ARG_BODY, Map.of("type", "string"),
                        ARG_ATTACHMENTS, Map.of("type", "array", "items", Map.of("type", "string")),
                        ARG_THREAD_ID, Map.of("type", "string")),
                List.of(ARG_SUBJECT, ARG_BODY),
                this::send);
    }

    Object send(Map<String, Object> args) throws Exception {
        List<String> to = stringList(args.get(ARG_TO));
        String subject = str(args, ARG_SUBJECT);
        String body = str(args, ARG_BODY);
        if (subject == null) throw new IllegalArgumentException("subject is required");
        if (body == null) throw new IllegalArgumentException("body is required");
        String threadId = str(args, ARG_THREAD_ID);
        if (to.isEmpty() && threadId == null) throw new IllegalArgumentException("to is required (or pass threadId to reply to the original sender)");

        List<File> files = new ArrayList<>();
        for (String raw : stringList(args.get(ARG_ATTACHMENTS))) {
            Path resolved = pathResolver.resolve(raw).orElseThrow(() -> new IllegalArgumentException(
                    "Attachment not found: " + raw + " (tried " + pathResolver.candidates(raw) + ")"));
            files.add(resolved.toFile());
        }

        SentMessage sent = gmail.send(userManager.getDefaultUserId(), to, subject, body, files, threadId);
        sentEmails.record(new SentEmail(sent.id(), sent.threadId(), String.join(LIST_SEPARATOR, to), subject, body,
                String.join(LIST_SEPARATOR, files.stream().map(File::getName).toList())));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("messageId", sent.id());
        result.put("threadId", sent.threadId());
        return result;
    }

    private static List<String> stringList(Object value) {
        if (value instanceof String s) return s.isBlank() ? List.of() : List.of(s.trim());
        if (value instanceof List<?> list) {
            return list.stream().filter(String.class::isInstance).map(o -> ((String) o).trim())
                    .filter(s -> !s.isEmpty()).toList();
        }
        return List.of();
    }
}
