package com.jobsearcher.mcp;

import com.jobsearcher.manager.SentEmailManager;
import com.jobsearcher.manager.UserManager;
import com.jobsearcher.service.email.GmailSmtpSender;
import com.jobsearcher.service.mail.MailAttachment;
import com.jobsearcher.service.mail.MailboxReader;
import com.jobsearcher.service.mail.MailboxReader.MailDetails;
import com.jobsearcher.service.mail.MailboxReader.MailHeader;
import com.jobsearcher.service.mail.MailboxReader.MailQuery;
import com.jobsearcher.service.mail.MailboxReader.MailSummary;
import com.jobsearcher.service.mail.MailboxReader.MailSummaryPage;
import io.modelcontextprotocol.server.McpServerFeatures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Checks argument parsing and result mapping of the email_list_messages / email_read_message tools against a mailbox test double. */
class EmailMcpToolsTest {

    private static final Long USER_ID = 7L;
    private static final String MESSAGE_ID = "18c2f0a1b2c3d4e5";
    private static final String THREAD_ID = "18c2f0a1b2c3d000";
    private static final Instant DATE = Instant.parse("2026-12-01T10:15:30Z");
    private static final String LABEL = "Job offers";
    private static final int REQUESTED_LIMIT = 500;
    private static final int REQUESTED_PAGE = 3;
    private static final int TOTAL = 245;

    private MailboxReader mailbox;
    private EmailMcpTools tools;

    @BeforeEach
    void setUp() {
        mailbox = mock(MailboxReader.class);
        UserManager userManager = mock(UserManager.class);
        when(userManager.getDefaultUserId()).thenReturn(USER_ID);
        tools = new EmailMcpTools(mock(GmailSmtpSender.class), mailbox, userManager,
                mock(SentEmailManager.class), mock(HostPathResolver.class));
    }

    @Test
    void registersListAndReadToolsNextToSend() {
        assertThat(tools.all()).extracting(spec -> spec.tool().name())
                .containsExactly("email_send_message", "email_list_messages", "email_read_message");
    }

    @Test
    void readToolRequiresOnlyMessageId() {
        McpServerFeatures.SyncToolSpecification read = tools.all().get(2);
        assertThat(read.tool().inputSchema()).containsEntry("required", List.of("messageId"));
    }

    @Test
    void listDefaultsToFirstInboxPage() {
        when(mailbox.list(eq(USER_ID), any())).thenReturn(new MailSummaryPage(List.of(), 0, false));

        tools.list(Map.of());

        MailQuery query = capturedQuery();
        assertThat(query.folder()).isEqualTo(MailboxReader.DEFAULT_FOLDER);
        assertThat(query.search()).isNull();
        assertThat(query.unreadOnly()).isFalse();
        assertThat(query.limit()).isEqualTo(MailQuery.DEFAULT_LIMIT);
        assertThat(query.page()).isEqualTo(MailQuery.FIRST_PAGE);
    }

    @Test
    void listPassesFiltersAndClampsLimit() {
        when(mailbox.list(eq(USER_ID), any())).thenReturn(new MailSummaryPage(List.of(), 0, false));

        tools.list(Map.of("folder", LABEL, "query", "from:hr@acme.com", "unreadOnly", true,
                "limit", REQUESTED_LIMIT, "page", REQUESTED_PAGE));

        MailQuery query = capturedQuery();
        assertThat(query.folder()).isEqualTo(LABEL);
        assertThat(query.search()).isEqualTo("from:hr@acme.com");
        assertThat(query.unreadOnly()).isTrue();
        assertThat(query.limit()).isEqualTo(MailQuery.MAX_LIMIT);
        assertThat(query.page()).isEqualTo(REQUESTED_PAGE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listMapsSummaries() {
        when(mailbox.list(eq(USER_ID), any())).thenReturn(new MailSummaryPage(List.of(summary()), TOTAL, true));

        Map<String, Object> result = (Map<String, Object>) tools.list(Map.of());

        assertThat(result).containsEntry("total", TOTAL).containsEntry("hasMore", true)
                .containsEntry("folder", MailboxReader.DEFAULT_FOLDER);
        List<Map<String, Object>> messages = (List<Map<String, Object>>) result.get("messages");
        assertThat(messages).singleElement().satisfies(m -> assertThat(m)
                .containsEntry("id", MESSAGE_ID)
                .containsEntry("threadId", THREAD_ID)
                .containsEntry("from", "HR <hr@acme.com>")
                .containsEntry("to", List.of("me@example.com"))
                .containsEntry("subject", "Interview")
                .containsEntry("date", DATE.toString())
                .containsEntry("snippet", "Hello")
                .containsEntry("isUnread", true)
                .containsEntry("hasAttachments", true));
    }

    @Test
    @SuppressWarnings("unchecked")
    void readMapsFullMessageWithoutRawHeadersByDefault() {
        when(mailbox.read(USER_ID, MailboxReader.DEFAULT_FOLDER, MESSAGE_ID)).thenReturn(Optional.of(details()));

        Map<String, Object> result = (Map<String, Object>) tools.read(Map.of("messageId", MESSAGE_ID));

        assertThat(result)
                .containsEntry("id", MESSAGE_ID)
                .containsEntry("cc", List.of("boss@acme.com"))
                .containsEntry("replyTo", List.of("hr@acme.com"))
                .containsEntry("messageIdHeader", "<abc@acme.com>")
                .containsEntry("textBody", "Hello")
                .containsEntry("htmlBody", "<p>Hello</p>")
                .containsEntry("attachments", List.of(new MailAttachment("offer.pdf", "application/pdf", 1024)))
                .doesNotContainKeys("headers", "snippet", "hasAttachments");
    }

    @Test
    @SuppressWarnings("unchecked")
    void readIncludesRawHeadersOnRequest() {
        when(mailbox.read(USER_ID, LABEL, MESSAGE_ID)).thenReturn(Optional.of(details()));

        Map<String, Object> result = (Map<String, Object>) tools.read(
                Map.of("messageId", MESSAGE_ID, "folder", LABEL, "includeAllHeaders", true));

        assertThat((List<MailHeader>) result.get("headers")).containsExactly(new MailHeader("X-Test", "1"));
    }

    @Test
    void readFailsWhenMessageIsNotInFolder() {
        when(mailbox.read(USER_ID, MailboxReader.DEFAULT_FOLDER, MESSAGE_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tools.read(Map.of("messageId", MESSAGE_ID)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not found");
    }

    @Test
    void readRequiresMessageId() {
        assertThatThrownBy(() -> tools.read(Map.of())).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(mailbox);
    }

    private MailQuery capturedQuery() {
        ArgumentCaptor<MailQuery> captor = ArgumentCaptor.forClass(MailQuery.class);
        verify(mailbox).list(eq(USER_ID), captor.capture());
        return captor.getValue();
    }

    private static MailSummary summary() {
        return new MailSummary(MESSAGE_ID, THREAD_ID, "HR <hr@acme.com>", List.of("me@example.com"), "Interview",
                DATE, "Hello", true, true);
    }

    private static MailDetails details() {
        return new MailDetails(summary(), List.of("boss@acme.com"), List.of("hr@acme.com"), "<abc@acme.com>",
                List.of(new MailHeader("X-Test", "1")), "Hello", "<p>Hello</p>",
                List.of(new MailAttachment("offer.pdf", "application/pdf", 1024)));
    }
}
