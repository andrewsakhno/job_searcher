package com.jobsearcher.model;

import jakarta.persistence.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "search_runs")
public class SearchRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String scraperName;
    private LocalDateTime runAt;
    private int jobsFetched;

    public SearchRun() {}

    public SearchRun(String scraperName, LocalDateTime runAt, int jobsFetched) {
        this.scraperName = scraperName;
        this.runAt = runAt;
        this.jobsFetched = jobsFetched;
    }

    public Long getId() { return id; }
    public String getScraperName() { return scraperName; }
    public LocalDateTime getRunAt() { return runAt; }
    public int getJobsFetched() { return jobsFetched; }
}
