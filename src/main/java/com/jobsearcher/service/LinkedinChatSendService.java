package com.jobsearcher.service;

import com.jobsearcher.manager.LinkedinBotLogManager;
import com.jobsearcher.manager.LinkedinChatAttachmentManager;
import com.jobsearcher.manager.LinkedinChatMessageManager;
import com.jobsearcher.manager.LinkedinManagedContactManager;
import com.jobsearcher.manager.LinkedinReadyDraftManager;
import com.jobsearcher.model.LinkedinChatMessage;
import com.jobsearcher.model.LinkedinReadyDraft;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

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

    /** Same cap {@code chat_download_attachment} inlines under — a file too big to inline both ways is rejected up front rather than blowing up the SSE payload or the chat_control_commands.payload_json column. */
    public static final long MAX_ATTACHMENT_BYTES = 15L * 1024 * 1024;
    /** 45s, not 30 — chat_send_message now navigates/opens the thread's tab first when it isn't already open (chrome-extension/sidepanel.js#ensureLinkedinThreadTab), and a full LinkedIn page load + SPA hydration can itself take 10-15s before the send even starts. */
    private static final long DEFAULT_TIMEOUT_SECONDS = 45;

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

    public SendOutcome send(String threadId, String text, List<AttachmentInput> attachments) {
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

        managedContactManager.markExternalControl(threadId, null, null);
        Map<String, Object> payload = new HashMap<>();
        payload.put("text", safeText);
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
        if (!sent) {
            Map<String, Object> failure = new HashMap<>(result);
            failure.putIfAbsent("error", "not sent");
            return new SendOutcome(false, String.valueOf(failure.get("error")), attachmentResults);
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
