package com.jobsearcher.web.sync;

public class LinkedinReadyDraftDto {
    private Long id;
    private String threadId;
    private String threadUrl;
    private String contactName;
    private String folder;
    private String replyText;
    private boolean confident;
    private String insertedAt;
    private boolean approvedForSend;
    private boolean sent;
    private String sentAt;
    private boolean needsAnswer;
    private String interpretation;
    private boolean cancelled;

    public LinkedinReadyDraftDto() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getThreadId() { return threadId; }
    public void setThreadId(String threadId) { this.threadId = threadId; }
    public String getThreadUrl() { return threadUrl; }
    public void setThreadUrl(String threadUrl) { this.threadUrl = threadUrl; }
    public String getContactName() { return contactName; }
    public void setContactName(String contactName) { this.contactName = contactName; }
    public String getFolder() { return folder; }
    public void setFolder(String folder) { this.folder = folder; }
    public String getReplyText() { return replyText; }
    public void setReplyText(String replyText) { this.replyText = replyText; }
    public boolean isConfident() { return confident; }
    public void setConfident(boolean confident) { this.confident = confident; }
    public String getInsertedAt() { return insertedAt; }
    public void setInsertedAt(String insertedAt) { this.insertedAt = insertedAt; }
    public boolean isApprovedForSend() { return approvedForSend; }
    public void setApprovedForSend(boolean approvedForSend) { this.approvedForSend = approvedForSend; }
    public boolean isSent() { return sent; }
    public void setSent(boolean sent) { this.sent = sent; }
    public String getSentAt() { return sentAt; }
    public void setSentAt(String sentAt) { this.sentAt = sentAt; }
    public boolean isNeedsAnswer() { return needsAnswer; }
    public void setNeedsAnswer(boolean needsAnswer) { this.needsAnswer = needsAnswer; }
    public String getInterpretation() { return interpretation; }
    public void setInterpretation(String interpretation) { this.interpretation = interpretation; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
}
