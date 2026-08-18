package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Periodic {@code amcheck} sweep over every btree index in the {@code public} schema — Postgres
 * itself has no checksums-off equivalent of "notice my own corruption" (see 2026-08-16 incident:
 * {@code uk_job_postings_job_id} silently let duplicate {@code job_id} rows through after an
 * unclean shutdown, surfacing only as Android sync's 500s weeks later). Runs {@code bt_index_check}
 * per index rather than one query over all of them, so one corrupt index doesn't abort the sweep
 * before the rest are checked.
 */
@Service
public class DatabaseIntegrityCheckService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseIntegrityCheckService.class);

    private final JdbcTemplate jdbc;
    private final TelegramNotificationService telegramService;
    private final JobSearcherProperties properties;

    public DatabaseIntegrityCheckService(JdbcTemplate jdbc,
                                          TelegramNotificationService telegramService,
                                          JobSearcherProperties properties) {
        this.jdbc = jdbc;
        this.telegramService = telegramService;
        this.properties = properties;
    }

    @Scheduled(
            fixedDelayString = "${job-searcher.integrity-check.interval:604800000}",
            initialDelay = 120_000
    )
    public void runSweep() {
        if (!properties.getIntegrityCheck().isEnabled()) {
            log.debug("DB integrity check is disabled, skipping.");
            return;
        }

        jdbc.execute("CREATE EXTENSION IF NOT EXISTS amcheck");

        List<Map<String, Object>> indexes = jdbc.queryForList("""
                SELECT c.oid AS oid, c.relname AS relname
                FROM pg_class c
                JOIN pg_index i ON i.indexrelid = c.oid
                JOIN pg_am a ON a.oid = c.relam
                WHERE a.amname = 'btree' AND c.relnamespace = 'public'::regnamespace
                """);

        List<String> corrupt = new ArrayList<>();
        for (Map<String, Object> row : indexes) {
            Number oid = (Number) row.get("oid");
            String name = (String) row.get("relname");
            try {
                jdbc.execute("SELECT bt_index_check(" + oid.longValue() + ", true)");
            } catch (Exception e) {
                corrupt.add(name);
                log.error("DB integrity check: index '{}' is corrupt: {}", name, e.getMessage());
            }
        }

        if (corrupt.isEmpty()) {
            log.info("DB integrity check: {} btree indexes verified clean.", indexes.size());
        } else {
            String alert = "<b>DB integrity check FAILED</b>\nCorrupt index(es): " + String.join(", ", corrupt)
                    + "\nRun REINDEX after deduping affected tables — see job_searcher chat history 2026-08-16 for the playbook.";
            telegramService.sendAlert(alert);
        }
    }
}
