package com.jobsearcher.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "filter_skills")
public class FilterSkills extends AbstractFilterState {

    public FilterSkills() {}

    public FilterSkills(String value, LocalDateTime updatedAt) {
        super(value, updatedAt);
    }
}
