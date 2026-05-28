package com.jobsearcher.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "filter_sources")
public class FilterSources extends AbstractFilterState {

    public FilterSources() {}

    public FilterSources(String value, LocalDateTime updatedAt) {
        super(value, updatedAt);
    }
}
