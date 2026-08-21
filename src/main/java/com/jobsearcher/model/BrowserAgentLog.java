package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One durable record of the goal-directed "Browser Agent" side-panel feature ({@code background.js}'s
 * {@code AgentRun}) being unable to make progress on a run — e.g. the tab was closed/navigated away,
 * a step request to {@link com.jobsearcher.service.BrowserAgentService} failed, or the run hit its
 * step cap. {@code AgentRun} already surfaces the same {@code message} transiently in the side panel's
 * history list; this table is the record that survives the panel closing or a container restart (SLF4J
 * log lines do not, per the Docker/WSL deployment), mirroring why {@link LinkedinBotLog} exists.
 */
@Entity
@Table(name = "browser_agent_logs")
public class BrowserAgentLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "goal", columnDefinition = "TEXT")
    private String goal;

    @Column(name = "url", columnDefinition = "TEXT")
    private String url;

    @Column(name = "message", nullable = false, columnDefinition = "TEXT")
    private String message;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected BrowserAgentLog() {}

    public BrowserAgentLog(String goal, String url, String message) {
        this.goal = goal;
        this.url = url;
        this.message = message;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getGoal() { return goal; }

    public String getUrl() { return url; }

    public String getMessage() { return message; }

    public LocalDateTime getCreatedAt() { return createdAt; }
}
