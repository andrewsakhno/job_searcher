package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A candidate-authored, freely-named text snippet (e.g. "phone contacts", "linkedin blurb") that
 * doesn't fit any of {@link com.jobsearcher.service.ExtensionDataService}'s fixed vacancy/CV/cover
 * letter blocks. Surfaced to the Chrome extension's side panel as just another {@code DataBlock}
 * (group "Markup"), so a page field with no matching built-in block can still be mapped to
 * candidate-supplied text. Managed from the Profile page's "Fields mapping" tab.
 */
@Entity
@Table(name = "markups")
public class Markup {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String text;

    /** Name (sans {@code .groovy}) of a script under {@code markup-macros/} that {@link com.jobsearcher.service.MarkupMacroService} runs against {@link #text} to resolve this Markup's value; {@code null}/blank means resolve to {@link #text} verbatim. */
    @Column(name = "macro")
    private String macro;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public Markup() {}

    public Markup(String name, String text) {
        this.name = name;
        this.text = text;
        this.createdAt = LocalDateTime.now();
        this.updatedAt = this.createdAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getText() { return text; }
    public void setText(String text) { this.text = text; }

    public String getMacro() { return macro; }
    public void setMacro(String macro) { this.macro = macro; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}
