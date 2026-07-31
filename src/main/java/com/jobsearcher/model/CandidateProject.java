package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One distinct project/work-experience entry extracted from the candidate's MASTER CV
 * ({@code js_properties.candidate_profile_text}), e.g. {@code "NBTY — Senior Backend Engineer
 * 2019-2021"}. Populated by {@link com.jobsearcher.service.CandidateProjectService}, which parses the
 * whole master CV via an LLM call the first time it's needed (and again whenever the master CV text
 * changes) and replaces the full row set in one go — this table is a derived cache, never edited
 * directly.
 *
 * <p>Backs the explicit "Project" dropdown on the Knowledge Bank UI (both {@code /profile}'s manual
 * form and the CV-match "interview me about this skill" widget), replacing free-text guessing with a
 * pick from the candidate's actual CV structure. {@link com.jobsearcher.model.KnowledgeBankEntry#getProject()}
 * stays a free-text column — a picked label is just copied in as a string, not a hard FK — since
 * DIALOGUE-sourced entries from the CV-generation clarification chat still arrive as LLM free text.
 */
@Entity
@Table(name = "candidate_projects")
public class CandidateProject {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "label", nullable = false)
    private String label;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public CandidateProject() {}

    public CandidateProject(String label, LocalDateTime createdAt) {
        this.label = label;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getLabel() { return label; }
    public void setLabel(String label) { this.label = label; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}
