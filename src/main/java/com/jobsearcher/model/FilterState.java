package com.jobsearcher.model;

import java.time.LocalDateTime;

public class FilterState {

    private String filterName;
    private String value;
    private LocalDateTime updatedAt;
    private boolean preferred;

    public FilterState() {}

    public FilterState(String filterName, String value, LocalDateTime updatedAt) {
        this.filterName = filterName;
        this.value = value;
        this.updatedAt = updatedAt;
    }

    public String getFilterName() { return filterName; }
    public void setFilterName(String filterName) { this.filterName = filterName; }

    public String getValue() { return value; }
    public void setValue(String value) { this.value = value; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public boolean isPreferred() { return preferred; }
    public void setPreferred(boolean preferred) { this.preferred = preferred; }
}
