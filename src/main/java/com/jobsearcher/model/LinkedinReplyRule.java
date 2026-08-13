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
 * phrase freshly each time rather than a fixed line to repeat verbatim (see
 * {@code LinkedinChatReplyService#buildPrompt}, which appends every row as one policy list and
 * instructs the model to match by meaning, not literal text, and to vary its wording between
 * occurrences).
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

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    protected LinkedinReplyRule() {}

    public LinkedinReplyRule(String situation, String guidance) {
        this.situation = situation;
        this.guidance = guidance;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getSituation() { return situation; }
    public void setSituation(String situation) { this.situation = situation; }

    public String getGuidance() { return guidance; }
    public void setGuidance(String guidance) { this.guidance = guidance; }

    public LocalDateTime getCreatedAt() { return createdAt; }
}
