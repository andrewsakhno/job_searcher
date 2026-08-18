package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One candidate-curated "if the recruiter does X, answer with the meaning of Y" rule for
 * {@link com.jobsearcher.service.LinkedinChatReplyService}: {@link #situation} names a recurring
 * recruiter behavior/intent (e.g. "asks for a phone number to keep talking"), {@link #guidance}
 * captures how the candidate actually wants that handled — in their own words, as an intent to
 * phrase freshly each time rather than a fixed line to repeat verbatim, and {@link #tone} names
 * 1-3 tone phrases (e.g. "warm, brief") to phrase that intent in (see
 * {@code LinkedinChatReplyService#rephraseGuidance}, which runs a dedicated LLM pass over every
 * row's guidance+tone before the main reply-drafting call, and
 * {@code LinkedinChatReplyService#buildPrompt}, which appends the rephrased result as one policy
 * list and instructs the model to match by meaning, not literal text).
 */
@Entity
@Table(name = "linkedin_reply_rules")
public class LinkedinReplyRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String situation;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String guidance;

    /** 1-3 short phrases describing the tone to rephrase {@link #guidance} in, e.g. "warm, brief" — nullable, existing rows predate this field. */
    @Column(columnDefinition = "TEXT")
    private String tone;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    protected LinkedinReplyRule() {}

    public LinkedinReplyRule(String situation, String guidance, String tone) {
        this.situation = situation;
        this.guidance = guidance;
        this.tone = tone;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getSituation() { return situation; }
    public void setSituation(String situation) { this.situation = situation; }

    public String getGuidance() { return guidance; }
    public void setGuidance(String guidance) { this.guidance = guidance; }

    public String getTone() { return tone; }
    public void setTone(String tone) { this.tone = tone; }

    public LocalDateTime getCreatedAt() { return createdAt; }
}
