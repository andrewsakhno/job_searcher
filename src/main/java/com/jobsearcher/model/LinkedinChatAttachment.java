package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One file the extension downloaded from a LinkedIn chat message and uploaded here — the webapp has no
 * LinkedIn session of its own, so it can never fetch {@link #sourceUrl} directly; the bytes always
 * arrive already-fetched from {@code chrome-extension/content.js#downloadLinkedInAttachment}, which runs
 * in the page's own origin and rides the candidate's session cookies (see
 * {@code ExtensionApiController#uploadLinkedinChatAttachment}). {@link #chatMessageId} is an FK-by-
 * convention only (no DB constraint), same idiom as {@code ExtensionFieldSelector#siteId} — it points at
 * {@link LinkedinChatMessage#getId()}. {@link #threadId} is denormalized from that same message row so
 * a whole thread's attachments (or its cleanup on {@code LinkedinChatMessageManager#deleteHistory}) can
 * be found/removed without a join.
 */
@Entity
@Table(name = "linkedin_chat_attachments")
public class LinkedinChatAttachment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "thread_id", nullable = false)
    private String threadId;

    @Column(name = "chat_message_id", nullable = false)
    private Long chatMessageId;

    @Column(name = "source_url", columnDefinition = "TEXT")
    private String sourceUrl;

    @Column(name = "file_name", nullable = false)
    private String fileName;

    @Column(name = "content_type")
    private String contentType;

    @Column(name = "file_size", nullable = false)
    private long fileSize;

    @Column(name = "data", nullable = false)
    private byte[] data;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected LinkedinChatAttachment() {}

    public LinkedinChatAttachment(String threadId, Long chatMessageId, String sourceUrl, String fileName,
                                   String contentType, byte[] data) {
        this.threadId = threadId;
        this.chatMessageId = chatMessageId;
        this.sourceUrl = sourceUrl;
        this.fileName = fileName;
        this.contentType = contentType;
        this.data = data;
        this.fileSize = data == null ? 0 : data.length;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getThreadId() { return threadId; }

    public Long getChatMessageId() { return chatMessageId; }

    public String getSourceUrl() { return sourceUrl; }

    public String getFileName() { return fileName; }

    public String getContentType() { return contentType; }

    public long getFileSize() { return fileSize; }

    public byte[] getData() { return data; }

    public LocalDateTime getCreatedAt() { return createdAt; }
}
