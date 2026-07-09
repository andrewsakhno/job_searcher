package com.jobsearcher.web.sync;

public class FilterEntryDto {
    private String filterType;
    private String value;
    private boolean preferred;
    private String addedAt;

    public FilterEntryDto() {}

    public FilterEntryDto(String filterType, String value, boolean preferred, String addedAt) {
        this.filterType = filterType;
        this.value = value;
        this.preferred = preferred;
        this.addedAt = addedAt;
    }

    public String getFilterType() { return filterType; }
    public void setFilterType(String filterType) { this.filterType = filterType; }
    public String getValue() { return value; }
    public void setValue(String value) { this.value = value; }
    public boolean isPreferred() { return preferred; }
    public void setPreferred(boolean preferred) { this.preferred = preferred; }
    public String getAddedAt() { return addedAt; }
    public void setAddedAt(String addedAt) { this.addedAt = addedAt; }
}
