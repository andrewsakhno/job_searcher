package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDateTime;

/**
 * One message in a managed LinkedIn thread's durable transcript — the webapp-side history/monitoring
 * log behind {@link LinkedinManagedContact}, distinct from {@link LinkedinBotLog}'s per-request
 * transcript snapshots (which capture what was fed into one drafting call, not the conversation itself).
 * {@code chrome-extension/content.js#scrapeLinkedInChat} always returns the whole visible thread
 * oldest-first with no stable per-message id, so {@link #position} (0-based index within that scraped
 * list) is the append-only ordering/dedup key: {@code LinkedinChatMessageManager#appendNew} only ever
 * inserts rows at or beyond the already-stored count for a thread.
 */
@Entity
@Table(name = "linkedin_chat_messages", uniqueConstraints = @UniqueConstraint(columnNames = {"thread_id", "position"}))
public class LinkedinChatMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "thread_id", nullable = false)
    private String threadId;

    @Column(name = "position", nullable = false)
    private int position;

    @Column(name = "sender", nullable = false)
    private String sender;

    @Column(name = "text", nullable = false, columnDefinition = "TEXT")
    private String text;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected LinkedinChatMessage() {}

    public LinkedinChatMessage(String threadId, int position, String sender, String text) {
        this.threadId = threadId;
        this.position = position;
        this.sender = sender;
        this.text = text;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getThreadId() { return threadId; }

    public int getPosition() { return position; }

    public String getSender() { return sender; }

    public String getText() { return text; }

    public LocalDateTime getCreatedAt() { return createdAt; }
}
