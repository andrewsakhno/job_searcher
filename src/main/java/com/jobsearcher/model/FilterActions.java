package com.jobsearcher.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "filter_actions")
public class FilterActions extends AbstractFilterState {

    public FilterActions() {}

    public FilterActions(String value, LocalDateTime updatedAt) {
        super(value, updatedAt);
    }
}
