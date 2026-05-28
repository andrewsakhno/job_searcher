package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;

import java.time.LocalDateTime;

@MappedSuperclass
public abstract class AbstractFilterState {

    @Id
    @Column(columnDefinition = "TEXT")
    private String value;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(columnDefinition = "boolean default false")
    private boolean preferred;

    protected AbstractFilterState() {}

    protected AbstractFilterState(String value, LocalDateTime updatedAt) {
        this.value = value;
        this.updatedAt = updatedAt;
    }

    public String getValue() { return value; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public boolean isPreferred() { return preferred; }
    public void setPreferred(boolean preferred) { this.preferred = preferred; }
}
