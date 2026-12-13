package com.jobsearcher.service;

import com.jobsearcher.manager.LinkedinBotLogManager;
import com.jobsearcher.manager.LinkedinChatAttachmentManager;
import com.jobsearcher.manager.LinkedinChatMessageManager;
import com.jobsearcher.manager.LinkedinManagedContactManager;
import com.jobsearcher.manager.LinkedinReadyDraftManager;
import com.jobsearcher.model.LinkedinChatMessage;
import com.jobsearcher.model.LinkedinMessageStatus;
import com.jobsearcher.model.LinkedinReadyDraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * Single place that actually dispatches a "send this into a LinkedIn thread" chat-control command
 * and records the outcome — shared by the {@code chat_send_message} MCP tool ({@code
 * com.jobsearcher.mcp.ExtensionMcpConfig}) and the webapp's own Profile-page composer ({@code
 * ExtensionApiController#sendLinkedinChatMessage}), so an external model and the candidate typing into
 * the web UI both go through the exact same bridge, external-control marking, and transcript/attachment
 * bookkeeping instead of two parallel implementations drifting apart.
 */
@Service
public class LinkedinChatSendService {

    private static final Logger log = LoggerFactory.getLogger(LinkedinChatSendService.class);

    /** Same cap {@code chat_download_attachment} inlines under — a file too big to inline both ways is rejected up front rather than blowing up the SSE payload or the chat_control_commands.payload_json column. */
    public static final long MAX_ATTACHMENT_BYTES = 15L * 1024 * 1024;
    /** Upper bound for a delayed ("insert, then let the extension's tick send") request — a longer window just risks the compose box going stale. */
    public static final int MAX_AUTO_SEND_DELAY_SECONDS = 3600;
    private static final String COMMAND_SEND_MESSAGE = "SEND_MESSAGE";
    private static final String PAYLOAD_TEXT = "text";
    private static final String PAYLOAD_AUTO_SEND_DELAY = "autoSendDelaySeconds";
    private static final String PAYLOAD_DRAFT_ID = "draftId";
    private static final String PAYLOAD_CONTACT_NAME = "contactName";
    private static final String PAYLOAD_REPLY_TO = "replyTo";
    private static final String REPLY_SENDER = "sender";
    private static final String REPLY_TEXT = "text";
    private static final String REPLY_OCCURRENCE_FROM_END = "occurrenceFromEnd";
    private static final String REPLY_LAST = "last";
    private static final String REPLY_SNIPPET = "snippet";
    private static final String RESULT_INSERTED = "inserted";
    /** 45s, not 30 — chat_send_message now navigates/opens the thread's tab first when it isn't already open (chrome-extension/sidepanel.js#ensureLinkedinThreadTab), and a full LinkedIn page load + SPA hydration can itself take 10-15s before the send even starts. */
    private static final long DEFAULT_TIMEOUT_SECONDS = 100; // 30s extension poll interval + tab navigation/send time

    private final ChatControlBridgeService chatControlBridgeService;
    private final LinkedinManagedContactManager managedContactManager;
    private final LinkedinChatMessageManager chatMessageManager;
    private final LinkedinChatAttachmentManager chatAttachmentManager;
    private final LinkedinReadyDraftManager readyDraftManager;
    private final LinkedinBotLogManager botLogManager;
    private final LinkedinAgentStatusService agentStatusService;

    public LinkedinChatSendService(ChatControlBridgeService chatControlBridgeService,
                                    LinkedinManagedContactManager managedContactManager,
                                    LinkedinChatMessageManager chatMessageManager,
                                    LinkedinChatAttachmentManager chatAttachmentManager,
                                    LinkedinReadyDraftManager readyDraftManager,
                                    LinkedinBotLogManager botLogManager,
                                    LinkedinAgentStatusService agentStatusService) {
        this.chatControlBridgeService = chatControlBridgeService;
        this.managedContactManager = managedContactManager;
        this.chatMessageManager = chatMessageManager;
        this.chatAttachmentManager = chatAttachmentManager;
        this.readyDraftManager = readyDraftManager;
        this.botLogManager = botLogManager;
        this.agentStatusService = agentStatusService;
    }

    /** One file to attach, as handed in by a caller — base64-encoded since it crosses the chat-control bridge (persisted JSON + an SSE event) the same way every other cross-boundary file transfer in this app does. */
    public record AttachmentInput(String fileName, String contentType, String dataBase64) {}

    /** {@code error} is set (and {@code sent} is false) either when the dispatch itself failed (no side panel open, timeout) or when the side panel reported {@code sent: false}; per-attachment outcomes are always returned so a caller can tell "message sent but this one file didn't attach" apart from a total failure. */
    public record SendOutcome(boolean sent, String error, List<Map<String, Object>> attachmentResults) {}

    /** {@code draftId} is the backing {@link LinkedinReadyDraft} the extension will report {@code mark-sent} for once its own tick clicks Send; {@code error} is set (and {@code queued} false) when the text never made it into the compose box. */
    public record QueuedOutcome(boolean queued, String error, Long draftId, int autoSendDelaySeconds) {}

    /**
     * Which message a send should be a native LinkedIn reply to. {@code messageId}, {@code position} and
     * {@code last} are mutually exclusive ways to address it; {@code snippet} additionally has to be
     * contained in the message found on the page, and addresses the latest such message when given alone.
     */
    public record ReplyTarget(Long messageId, Integer position, boolean last, String snippet) {
        private boolean isRequested() {
            return messageId != null || position != null || last || (snippet != null && !snippet.isBlank());
        }
    }

    /** {@code payload} is what the extension needs to find the message on the page; null when no reply was requested. {@code error} is set when the requested target cannot be addressed. */
    private record ResolvedReply(Map<String, Object> payload, String error) {}

    /**
     * Turns a {@link ReplyTarget} into the sender/text the content script looks for. Transcript positions
     * cannot address the page directly: the transcript also holds DRAFT rows and older messages LinkedIn
     * has not loaded, so the extension matches by content, with {@code occurrenceFromEnd} telling identical
     * messages apart. {@code last} is left for the page to resolve, which also sees messages not logged yet.
     */
    private ResolvedReply resolveReply(String threadId, ReplyTarget target) {
        if (target == null || !target.isRequested()) return new ResolvedReply(null, null);
        if (Stream.of(target.messageId() != null, target.position() != null, target.last()).filter(Boolean::booleanValue).count() > 1) {
            return new ResolvedReply(null, "replyToMessageId, replyToPosition and replyToLast are mutually exclusive");
        }
        Map<String, Object> payload = new HashMap<>();
        if (target.snippet() != null && !target.snippet().isBlank()) payload.put(REPLY_SNIPPET, target.snippet());
        if (target.messageId() == null && target.position() == null) {
            payload.put(REPLY_LAST, target.last());
            return new ResolvedReply(payload, null);
        }
        List<LinkedinChatMessage> history = chatMessageManager.findHistory(threadId);
        Optional<LinkedinChatMessage> found = history.stream()
                .filter(m -> target.messageId() != null ? target.messageId().equals(m.getId()) : target.position() == m.getPosition())
                .findFirst();
        if (found.isEmpty()) {
            return new ResolvedReply(null, "No message " + (target.messageId() != null ? "with id " + target.messageId() : "at position " + target.position())
                    + " in thread " + threadId);
        }
        LinkedinChatMessage message = found.get();
        if (message.getStatus() == LinkedinMessageStatus.DRAFT) {
            return new ResolvedReply(null, "Message " + message.getId() + " is an unsent draft and cannot be replied to");
        }
        long occurrenceFromEnd = history.stream()
                .filter(m -> m.getPosition() > message.getPosition() && m.getStatus() != LinkedinMessageStatus.DRAFT
                        && Objects.equals(m.getSender(), message.getSender()) && Objects.equals(m.getText(), message.getText()))
                .count();
        payload.put(REPLY_SENDER, message.getSender());
        payload.put(REPLY_TEXT, message.getText() == null ? "" : message.getText());
        payload.put(REPLY_OCCURRENCE_FROM_END, occurrenceFromEnd);
        return new ResolvedReply(payload, null);
    }

    /**
     * Delayed counterpart to {@link #send}: the extension only types the text into the compose box and
     * hands it to its own auto-send machinery (countdown + cancel widget, 1-minute tick, {@code mark-sent})
     * instead of clicking Send right away — the same flow a locally-drafted reply goes through, so the
     * candidate gets a window to review/cancel an externally-authored message too. A backing
     * {@link LinkedinReadyDraft} (+ a DRAFT transcript row) is created up front so that flow has something
     * to report {@code mark-sent} against; if the insert fails it is cancelled again rather than left pending.
     * Text only — attachments need the immediate path.
     */
    public QueuedOutcome queueForAutoSend(String threadId, String text, int delaySeconds, ReplyTarget replyTarget) {
        if (text == null || text.isBlank()) {
            return new QueuedOutcome(false, "text is required for a delayed send", null, delaySeconds);
        }
        if (delaySeconds <= 0 || delaySeconds > MAX_AUTO_SEND_DELAY_SECONDS) {
            return new QueuedOutcome(false, "autoSendDelaySeconds must be between 1 and " + MAX_AUTO_SEND_DELAY_SECONDS, null, delaySeconds);
        }
        ResolvedReply reply = resolveReply(threadId, replyTarget);
        if (reply.error() != null) return new QueuedOutcome(false, reply.error(), null, delaySeconds);
        managedContactManager.markExternalControl(threadId, null, null);
        String contactName = managedContactManager.findContactName(threadId).orElse(null);
        LinkedinReadyDraft draft = readyDraftManager.create(threadId, null, contactName, null, text, true);
        chatMessageManager.createDraft(threadId, text, draft.getId());

        Map<String, Object> payload = new HashMap<>();
        payload.put(PAYLOAD_TEXT, text);
        payload.put(PAYLOAD_AUTO_SEND_DELAY, delaySeconds);
        payload.put(PAYLOAD_DRAFT_ID, draft.getId());
        if (contactName != null) payload.put(PAYLOAD_CONTACT_NAME, contactName);
        if (reply.payload() != null) payload.put(PAYLOAD_REPLY_TO, reply.payload());

        Map<String, Object> result;
        try {
            result = chatControlBridgeService.dispatchAndWait(COMMAND_SEND_MESSAGE, threadId, payload, DEFAULT_TIMEOUT_SECONDS).get();
        } catch (ExecutionException e) {
            abandonDraft(draft.getId());
            boolean timedOut = e.getCause() instanceof TimeoutException;
            return new QueuedOutcome(false, timedOut
                    ? "No response from the extension within " + DEFAULT_TIMEOUT_SECONDS
                            + "s. Is a LinkedIn messaging tab open on this thread, with the side panel open?"
                    : "Failed: " + e.getCause(), null, delaySeconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            abandonDraft(draft.getId());
            return new QueuedOutcome(false, "Interrupted", null, delaySeconds);
        }
        if (!Boolean.TRUE.equals(result.get(RESULT_INSERTED))) {
            abandonDraft(draft.getId());
            String error = String.valueOf(result.getOrDefault("error", "text was not inserted into the compose box"));
            log.warn("Delayed LinkedIn send to thread {} not queued (draft row stays DRAFT): {}", threadId, error);
            return new QueuedOutcome(false, error, null, delaySeconds);
        }
        return new QueuedOutcome(true, null, draft.getId(), delaySeconds);
    }

    /** The insert never happened, so nothing should ever be sent or shown as pending for this draft. */
    private void abandonDraft(Long draftId) {
        readyDraftManager.setCancelled(draftId, true);
        readyDraftManager.dismiss(draftId);
    }

    public SendOutcome send(String threadId, String text, List<AttachmentInput> attachments) {
        return send(threadId, text, attachments, null);
    }

    public SendOutcome send(String threadId, String text, List<AttachmentInput> attachments, ReplyTarget replyTarget) {
        String safeText = text == null ? "" : text;
        List<AttachmentInput> safeAttachments = attachments == null ? List.of() : attachments;
        if (safeText.isBlank() && safeAttachments.isEmpty()) {
            return new SendOutcome(false, "text or at least one attachment is required", List.of());
        }
        for (AttachmentInput a : safeAttachments) {
            if (a.dataBase64() == null || a.fileName() == null || a.fileName().isBlank()) {
                return new SendOutcome(false, "each attachment needs fileName and dataBase64", List.of());
            }
            // Rough size check straight off the base64 length (base64 is ~4/3 the size of the raw bytes) —
            // cheap enough to skip decoding just to reject an oversized file.
            long approxBytes = a.dataBase64().length() * 3L / 4;
            if (approxBytes > MAX_ATTACHMENT_BYTES) {
                return new SendOutcome(false, a.fileName() + " exceeds the " + (MAX_ATTACHMENT_BYTES / (1024 * 1024)) + "MB attachment limit", List.of());
            }
        }

        ResolvedReply reply = resolveReply(threadId, replyTarget);
        if (reply.error() != null) return new SendOutcome(false, reply.error(), List.of());

        managedContactManager.markExternalControl(threadId, null, null);
        Map<String, Object> payload = new HashMap<>();
        payload.put("text", safeText);
        if (reply.payload() != null) payload.put(PAYLOAD_REPLY_TO, reply.payload());
        if (!safeAttachments.isEmpty()) {
            List<Map<String, Object>> attachmentPayload = new ArrayList<>();
            for (AttachmentInput a : safeAttachments) {
                attachmentPayload.add(Map.of(
                        "name", a.fileName(),
                        "contentType", a.contentType() == null ? "" : a.contentType(),
                        "dataBase64", a.dataBase64()
                ));
            }
            payload.put("attachments", attachmentPayload);
        }

        CompletableFuture<Map<String, Object>> future = chatControlBridgeService.dispatchAndWait(
                "SEND_MESSAGE", threadId, payload, DEFAULT_TIMEOUT_SECONDS);
        Map<String, Object> result;
        try {
            result = future.get();
        } catch (ExecutionException e) {
            boolean timedOut = e.getCause() instanceof TimeoutException;
            return new SendOutcome(false, timedOut
                    ? "No response from the extension within " + DEFAULT_TIMEOUT_SECONDS
                            + "s. Is a LinkedIn messaging tab open on this thread, with the side panel open?"
                    : "Failed: " + e.getCause(), List.of());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new SendOutcome(false, "Interrupted", List.of());
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> attachmentResults = (List<Map<String, Object>>) result.getOrDefault("attachmentResults", List.of());
        boolean sent = Boolean.TRUE.equals(result.get("sent"));
        // Never record a SEND transcript row unless the extension confirmed the message actually posted.
        if (!sent) {
            String error = String.valueOf(result.getOrDefault("error", "not sent"));
            log.warn("LinkedIn send to thread {} failed, nothing recorded as SEND (inserted={}): {}",
                    threadId, result.get(RESULT_INSERTED), error);
            return new SendOutcome(false, error, attachmentResults);
        }

        LinkedinChatMessage saved = chatMessageManager.recordSent(threadId, safeText);
        for (int i = 0; i < safeAttachments.size(); i++) {
            boolean attachmentOk = i < attachmentResults.size() && Boolean.TRUE.equals(attachmentResults.get(i).get("ok"));
            if (!attachmentOk) continue; // only persist attachments the content script actually confirmed attaching
            AttachmentInput a = safeAttachments.get(i);
            byte[] data = Base64.getDecoder().decode(a.dataBase64());
            chatAttachmentManager.save(threadId, saved.getId(), null, a.fileName(), a.contentType(), data);
        }
        closeOutstandingReadyDraft(threadId);
        return new SendOutcome(true, null, attachmentResults);
    }

    /**
     * This send path bypasses the extension's own "Approve & Send" flow entirely, so nothing else
     * ever tells a still-outstanding {@link LinkedinReadyDraft} for this thread that its reply already
     * went out — same {@code sent}/bot-log/agent-status cascade {@code ExtensionApiController#markSent}
     * runs when the extension itself clicks Send, kept in sync here so a direct chat_send_message/webapp
     * composer send closes the loop too instead of leaving the Android/webapp card stuck "actionable"
     * forever.
     */
    private void closeOutstandingReadyDraft(String threadId) {
        readyDraftManager.findOutstanding(threadId).ifPresent(draft -> {
            readyDraftManager.markSent(draft.getId());
            botLogManager.markSentByReadyDraftId(draft.getId(), draft.textToSend());
            chatMessageManager.markSent(draft.getId());
            agentStatusService.publish("sent", draft.getThreadId(), draft.getContactName(), draft.textToSend());
        });
    }
}
