package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One skill/technology name in the candidate's skill list — the {@code /profile} "Skills" tab table.
 * Populated either by hand or by {@link com.jobsearcher.service.SkillExtractionService} (LLM extraction
 * from the master CV). Read by {@link com.jobsearcher.service.VectorMatchService} and
 * {@link com.jobsearcher.service.SkillGapService} as the candidate's own side of skill-coverage
 * scoring, together with the {@code knowledge_bank_entries} table — replaces the old flat
 * {@code candidate_skills} CSV {@code js_properties} value.
 */
@Entity
@Table(name = "candidate_skills")
public class CandidateSkill {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "skill", nullable = false)
    private String skill;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public CandidateSkill() {}

    public CandidateSkill(String skill, LocalDateTime createdAt) {
        this.skill = skill;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getSkill() { return skill; }
    public void setSkill(String skill) { this.skill = skill; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}
