package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * Full audit trail of one {@link com.jobsearcher.service.LinkedinChatReplyService#runGenerate}
 * call — both the internal decision (prompt sent to the LLM, its raw response, the parsed
 * confident/interpretation verdict) and, once the loop closes, what was actually sent to the
 * LinkedIn contact. Written on every call, confident or not, unlike {@link LinkedinReadyDraft}
 * which only exists for confident results — this is the durable, webapp-side record that survives
 * container restarts (SLF4J log lines do not, per the Docker/WSL deployment).
 */
@Entity
@Table(name = "linkedin_bot_logs")
public class LinkedinBotLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "thread_id")
    private String threadId;

    @Column(name = "thread_url", columnDefinition = "TEXT")
    private String threadUrl;

    @Column(name = "contact_name")
    private String contactName;

    @Column(name = "folder")
    private String folder;

    @Column(name = "instructions", columnDefinition = "TEXT")
    private String instructions;

    @Column(name = "candidate_answer", columnDefinition = "TEXT")
    private String candidateAnswer;

    /** Raw conversation transcript (JSON array of {@code {sender, text}}) fed into the prompt. */
    @Column(name = "request_transcript", columnDefinition = "TEXT")
    private String requestTranscript;

    /** Full prompt actually submitted to the LLM, including CV, transcript, and reply-rule policies. */
    @Column(name = "prompt", nullable = false, columnDefinition = "TEXT")
    private String prompt;

    /** Raw LLM response, before JSON parsing. */
    @Column(name = "llm_response", nullable = false, columnDefinition = "TEXT")
    private String llmResponse;

    @Column(name = "reply", columnDefinition = "TEXT")
    private String reply;

    @Column(name = "confident", nullable = false)
    private boolean confident;

    @Column(name = "interpretation", columnDefinition = "TEXT")
    private String interpretation;

    @Column(name = "inserted_at", nullable = false)
    private LocalDateTime insertedAt;

    /** Set once a confident result creates a {@link LinkedinReadyDraft}, so the two rows can be cross-referenced. */
    @Column(name = "ready_draft_id")
    private Long readyDraftId;

    @Column(name = "sent", nullable = false)
    private boolean sent;

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

    /** The text that actually went out — may differ from {@link #reply} if the candidate edited it before sending. */
    @Column(name = "sent_text", columnDefinition = "TEXT")
    private String sentText;

    protected LinkedinBotLog() {}

    public LinkedinBotLog(String threadId, String threadUrl, String contactName, String folder,
                           String instructions, String candidateAnswer, String requestTranscript,
                           String prompt, String llmResponse, String reply, boolean confident,
                           String interpretation) {
        this.threadId = threadId;
        this.threadUrl = threadUrl;
        this.contactName = contactName;
        this.folder = folder;
        this.instructions = instructions;
        this.candidateAnswer = candidateAnswer;
        this.requestTranscript = requestTranscript;
        this.prompt = prompt;
        this.llmResponse = llmResponse;
        this.reply = reply;
        this.confident = confident;
        this.interpretation = interpretation;
        this.insertedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getThreadId() { return threadId; }

    public String getThreadUrl() { return threadUrl; }

    public String getContactName() { return contactName; }

    public String getFolder() { return folder; }

    public String getInstructions() { return instructions; }

    public String getCandidateAnswer() { return candidateAnswer; }

    public String getRequestTranscript() { return requestTranscript; }

    public String getPrompt() { return prompt; }

    public String getLlmResponse() { return llmResponse; }

    public String getReply() { return reply; }

    public boolean isConfident() { return confident; }

    public String getInterpretation() { return interpretation; }

    public LocalDateTime getInsertedAt() { return insertedAt; }

    public Long getReadyDraftId() { return readyDraftId; }
    public void setReadyDraftId(Long readyDraftId) { this.readyDraftId = readyDraftId; }

    public boolean isSent() { return sent; }
    public void setSent(boolean sent) { this.sent = sent; }

    public LocalDateTime getSentAt() { return sentAt; }
    public void setSentAt(LocalDateTime sentAt) { this.sentAt = sentAt; }

    public String getSentText() { return sentText; }
    public void setSentText(String sentText) { this.sentText = sentText; }
}
