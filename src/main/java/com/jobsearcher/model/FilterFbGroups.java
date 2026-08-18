package com.jobsearcher.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "filter_fb_groups")
public class FilterFbGroups extends AbstractFilterState {

    public FilterFbGroups() {}

    public FilterFbGroups(String value, LocalDateTime updatedAt) {
        super(value, updatedAt);
    }
}
