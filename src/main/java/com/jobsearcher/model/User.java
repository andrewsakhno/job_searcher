package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A single application user. Deliberately minimal — just the id and a creation timestamp — because
 * no real authentication exists yet: the table is seeded with exactly one row by {@code DefaultUserSeeder}.
 *
 * <p>The primary key is a real auto-increment integer ({@code IDENTITY}), matching every other
 * surrogate PK in this codebase (e.g. {@link GeneratedCv#getId()},
 * {@link JobApplicationEmailMatch#getId()}) — Hibernate/Postgres assign it (typically {@code 1} for the
 * single seeded row). It is deliberately <em>not</em> the {@link DefaultUser#ID} String
 * ("default-user"): that placeholder is a separate, still-String scheme stamped onto the {@code user_id}
 * columns of {@code job_postings}/{@code notes}/{@code archived_vacancies}/{@code generated_cvs}/etc.,
 * which nothing joins against this table (an informal marker, no real FK). This real integer id is what
 * the per-user Gmail-sync data keys off — see {@link UserGmailCredentials} and {@code GmailSeenMessage},
 * both keyed by this {@code users.id}. Callers that need "the current user's id" resolve it at runtime
 * via {@code UserManager.getDefaultUserId()} rather than a compile-time constant.
 *
 * <p>When a future Google/Firebase auth rollout arrives it only has to change <em>where the id comes
 * from</em> — the data model already carries it. The {@code users} table is created automatically by
 * Hibernate {@code ddl-auto: update} on startup.
 */
@Entity
@Table(name = "users")
public class User {

    /** Auto-increment surrogate PK (Postgres IDENTITY); assigned by the DB, never forced to a business key. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    public User() {}

    public User(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
