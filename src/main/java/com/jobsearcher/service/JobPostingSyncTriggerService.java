package com.jobsearcher.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Makes {@code job_postings.last_modified_at} a database-guaranteed "this row changed" marker,
 * independent of whichever client wrote it — Hibernate, a raw {@code psql}/MCP query, a migration,
 * anything. {@code JobPostingRepository.findPendingAndroidSync} decides what to (re)send to Android
 * purely by comparing {@code last_modified_at} against the last confirmed {@code android_synced_at}
 * version, so a row can only silently stop syncing if nothing ever touches it again — never because
 * some particular write path forgot to flag it. Before this trigger, that flagging was a JPA
 * {@code @PreUpdate} hook on {@link com.jobsearcher.model.JobPosting}, which (by construction) only
 * fired for writes that went through that entity — a direct SQL edit to {@code marked} could leave
 * Android showing a stale value forever with no way to notice.
 */
@Service
public class JobPostingSyncTriggerService {

    private static final Logger log = LoggerFactory.getLogger(JobPostingSyncTriggerService.class);

    private final JdbcTemplate jdbcTemplate;

    public JobPostingSyncTriggerService() {
        this(null);
    }

    @Autowired
    public JobPostingSyncTriggerService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * The {@code - 'last_modified_at' - 'android_synced_at' - 'android_delivered_at'} jsonb key
     * removal is deliberately an exclude-list, not an include-list of "columns that matter": a
     * newly added column is covered automatically, so nobody has to remember to teach this trigger
     * about it (the exact failure mode that let {@code marked} silently drift in the first place).
     * Excluding the three sync-bookkeeping columns themselves stops {@code confirmAndroidSynced}'s
     * own bulk update (which only touches {@code android_synced_at}) from bumping
     * {@code last_modified_at} right back up and making the row look perpetually pending.
     */
    @PostConstruct
    void ensureTrigger() {
        if (jdbcTemplate == null) return;
        try {
            jdbcTemplate.execute("""
                    CREATE OR REPLACE FUNCTION jp_bump_last_modified_at() RETURNS trigger AS $$
                    BEGIN
                        IF to_jsonb(NEW) - 'last_modified_at' - 'android_synced_at' - 'android_delivered_at'
                           IS DISTINCT FROM
                           to_jsonb(OLD) - 'last_modified_at' - 'android_synced_at' - 'android_delivered_at'
                        THEN
                            NEW.last_modified_at := now();
                        END IF;
                        RETURN NEW;
                    END;
                    $$ LANGUAGE plpgsql
                    """);
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_jp_bump_last_modified ON job_postings");
            jdbcTemplate.execute("""
                    CREATE TRIGGER trg_jp_bump_last_modified
                    BEFORE UPDATE ON job_postings
                    FOR EACH ROW EXECUTE FUNCTION jp_bump_last_modified_at()
                    """);
        } catch (Exception e) {
            log.warn("JobPostingSyncTriggerService: could not ensure last_modified_at trigger: {}", e.getMessage());
        }
    }
}
