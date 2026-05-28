package com.jobsearcher.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "filter_locations")
public class FilterLocations extends AbstractFilterState {

    public FilterLocations() {}

    public FilterLocations(String value, LocalDateTime updatedAt) {
        super(value, updatedAt);
    }
}
