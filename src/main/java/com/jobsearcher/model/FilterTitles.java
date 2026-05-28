package com.jobsearcher.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "filter_titles")
public class FilterTitles extends AbstractFilterState {

    public FilterTitles() {}

    public FilterTitles(String value, LocalDateTime updatedAt) {
        super(value, updatedAt);
    }
}
