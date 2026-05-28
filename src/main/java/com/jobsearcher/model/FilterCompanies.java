package com.jobsearcher.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "filter_companies")
public class FilterCompanies extends AbstractFilterState {

    public FilterCompanies() {}

    public FilterCompanies(String value, LocalDateTime updatedAt) {
        super(value, updatedAt);
    }
}
