package com.jobsearcher.repository;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.scraper.LocationParser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.regex.Pattern;

/**
 * JdbcTemplate-based access to per-scraper staging tables
 * {@code staging_jobs_<key>} (key = {@code JobScraper#getKey()}).
 *
 * Each scraper writes raw fetch results to its own staging table during
 * the parallel fan-out phase; after all scrapers finish, the orchestrator
 * drains every table into {@code job_postings} and truncates them.
 *
 * Schema is created idempotently via {@link #ensureTable(String)} at startup.
 * Conflict-on-PK uses Postgres {@code ON CONFLICT DO NOTHING}.
 */
@Repository
public class StagingJobRepository {

    private static final Pattern KEY_PATTERN = Pattern.compile("[a-z0-9_]+");

    private final JdbcTemplate jdbc;

    public StagingJobRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void ensureTable(String key) {
        jdbc.execute("CREATE TABLE IF NOT EXISTS " + table(key) + " (" +
                "job_id VARCHAR(255) PRIMARY KEY, " +
                "title VARCHAR(500), " +
                "company VARCHAR(500), " +
                "location VARCHAR(500), " +
                "url VARCHAR(1000), " +
                "source VARCHAR(255), " +
                "salary VARCHAR(500), " +
                "skills VARCHAR(2000), " +
                "description TEXT, " +
                "discovered_at TIMESTAMP)");
    }

    public long count(String key) {
        Long c = jdbc.queryForObject("SELECT COUNT(*) FROM " + table(key), Long.class);
        return c == null ? 0L : c;
    }

    public void insertAll(String key, List<JobPosting> jobs) {
        if (jobs == null || jobs.isEmpty()) return;
        String sql = "INSERT INTO " + table(key) + " " +
                "(job_id, title, company, location, url, source, salary, skills, description, discovered_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT (job_id) DO NOTHING";
        jdbc.batchUpdate(sql, jobs, jobs.size(), (ps, job) -> {
            ps.setString(1, job.getJobId());
            ps.setString(2, job.getTitle());
            ps.setString(3, job.getCompany());
            // Write locations as comma-separated string
            List<String> locs = job.getLocations();
            String locStr = (locs == null || locs.isEmpty()) ? null : String.join(",", locs);
            ps.setString(4, locStr);
            ps.setString(5, job.getUrl());
            ps.setString(6, job.getSource());
            ps.setString(7, job.getSalary());
            ps.setString(8, job.getSkills());
            ps.setString(9, job.getDescription());
            ps.setObject(10, job.getDiscoveredAt() == null
                    ? null : Timestamp.valueOf(job.getDiscoveredAt()));
        });
    }

    public List<JobPosting> readAll(String key) {
        return jdbc.query(
                "SELECT job_id, title, company, location, url, source, salary, skills, " +
                "description, discovered_at FROM " + table(key),
                (rs, n) -> {
                    JobPosting j = new JobPosting();
                    j.setJobId(rs.getString("job_id"));
                    j.setTitle(rs.getString("title"));
                    j.setCompany(rs.getString("company"));
                    // Read location string and parse back to list
                    String locStr = rs.getString("location");
                    j.setLocations(LocationParser.parse(locStr));
                    j.setUrl(rs.getString("url"));
                    j.setSource(rs.getString("source"));
                    j.setSalary(rs.getString("salary"));
                    j.setSkills(rs.getString("skills"));
                    j.setDescription(rs.getString("description"));
                    Timestamp ts = rs.getTimestamp("discovered_at");
                    j.setDiscoveredAt(ts == null ? null : ts.toLocalDateTime());
                    j.setNotified(false);
                    return j;
                });
    }

    public void truncate(String key) {
        jdbc.execute("DELETE FROM " + table(key));
    }

    private static String table(String key) {
        if (key == null || !KEY_PATTERN.matcher(key).matches()) {
            throw new IllegalArgumentException("Invalid staging table key: " + key);
        }
        return "staging_jobs_" + key;
    }
}
