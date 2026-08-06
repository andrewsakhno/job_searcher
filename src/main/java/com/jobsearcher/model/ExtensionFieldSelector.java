package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One learned mapping "this XPath on this site holds this candidate-data field", recorded by hand
 * via the Chrome extension's pick mode (click a form field, pick the matching data block). Upsert
 * key is {@code (siteId, xpath)} — re-picking the same element just overwrites which data key it
 * maps to. {@code siteId} is an FK-by-convention only (no DB constraint, mirroring
 * {@code AppliedVacancy.jobPostingId}) to keep the write path a single insert/update without a join.
 *
 * <p>Deliberately holds only site+xpath+dataKey — no per-vacancy data, no fill logic — so a future
 * automation pass (or an MCP tool) can read this table to drive filling without this app knowing
 * anything about that consumer.
 */
@Entity
@Table(name = "extension_field_selectors", indexes = {
    @Index(name = "idx_efs_site_id", columnList = "site_id")
})
public class ExtensionFieldSelector {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "site_id", nullable = false)
    private Long siteId;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String xpath;

    @Column(name = "data_key", nullable = false)
    private String dataKey;

    private String label;

    /** Free text captured at pick time (placeholder/aria-label/name/associated `<label>`) — used for fuzzy suggestion matching, not for filling. */
    @Column(name = "element_hint", columnDefinition = "TEXT")
    private String elementHint;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public ExtensionFieldSelector() {}

    public ExtensionFieldSelector(Long siteId, String xpath, String dataKey, String label, String elementHint) {
        this.siteId = siteId;
        this.xpath = xpath;
        this.dataKey = dataKey;
        this.label = label;
        this.elementHint = elementHint;
        this.createdAt = LocalDateTime.now();
        this.updatedAt = this.createdAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getSiteId() { return siteId; }
    public void setSiteId(Long siteId) { this.siteId = siteId; }

    public String getXpath() { return xpath; }
    public void setXpath(String xpath) { this.xpath = xpath; }

    public String getDataKey() { return dataKey; }
    public void setDataKey(String dataKey) { this.dataKey = dataKey; }

    public String getLabel() { return label; }
    public void setLabel(String label) { this.label = label; }

    public String getElementHint() { return elementHint; }
    public void setElementHint(String elementHint) { this.elementHint = elementHint; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}
