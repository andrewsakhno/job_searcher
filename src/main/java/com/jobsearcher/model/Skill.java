package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.Objects;

/**
 * One row per distinct skill name — the standing skill vocabulary, independent of any single
 * vacancy's lifecycle. {@link JobPosting}/{@code ArchivedJobPosting} reference these rows through
 * the {@code vacancy_skills}/{@code archived_vacancy_skills} join tables, so purging or archiving a
 * vacancy only ever removes its link row, never the {@link Skill} itself — see {@code
 * SkillCanonicalizationService} for how new names are resolved onto an existing row instead of
 * creating a case/whitespace-drifted duplicate.
 */
@Entity
@Table(name = "skills")
public class Skill {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String name;

    /** Marks a vocabulary row that isn't really a skill (e.g. a stray tag/level mistakenly canonicalized) — see {@code JobPostingRepository#updateSkillsIfMissing}, which excludes these rows from its name-match backfill. */
    @Column(name = "not_skill", nullable = false)
    private boolean notSkill = false;

    protected Skill() {}

    public Skill(String name) {
        this.name = name;
    }

    public Long getId() { return id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public boolean isNotSkill() { return notSkill; }
    public void setNotSkill(boolean notSkill) { this.notSkill = notSkill; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Skill other)) return false;
        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}
