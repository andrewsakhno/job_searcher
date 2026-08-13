package com.jobsearcher.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "filter_sub_sources")
public class FilterSubSources extends AbstractFilterState {

    public FilterSubSources() {}

    public FilterSubSources(String value, LocalDateTime updatedAt) {
        super(value, updatedAt);
    }
}
