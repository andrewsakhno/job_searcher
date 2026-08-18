package com.jobsearcher.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "filter_fb_authors")
public class FilterFbAuthors extends AbstractFilterState {

    public FilterFbAuthors() {}

    public FilterFbAuthors(String value, LocalDateTime updatedAt) {
        super(value, updatedAt);
    }
}
