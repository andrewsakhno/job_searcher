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
 * A job site domain (e.g. {@code hh.ru}) the Chrome extension has learned field selectors for.
 * Kept as its own table (rather than a plain string column on {@link ExtensionFieldSelector}) so a
 * future automation pass can list known sites without scanning the selector table.
 */
@Entity
@Table(name = "extension_sites", uniqueConstraints = @UniqueConstraint(columnNames = "domain"))
public class ExtensionSite {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String domain;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public ExtensionSite() {}

    public ExtensionSite(String domain) {
        this.domain = domain;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getDomain() { return domain; }
    public void setDomain(String domain) { this.domain = domain; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}
