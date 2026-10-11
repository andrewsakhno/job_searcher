package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * Daily cron mirror of the "Compact vacancies" / "Purge archive" buttons on the vacancies page
 * ({@code JobApiController#compact}/{@code #purgeArchive}) — reuses the exact same
 * {@link JobPostingManager#compact} / {@link JobPostingManager#purgeArchived} calls, with the day
 * thresholds read from the same {@code compact_days}/{@code purge_archive_days} {@link JsProperty}
 * rows the UI reads/writes, so this always runs with whatever is currently configured there.
 */
@Service
public class VacancyMaintenanceScheduler {

    private static final Logger log = LoggerFactory.getLogger(VacancyMaintenanceScheduler.class);
    private static final int DEFAULT_COMPACT_DAYS = 10;
    private static final int DEFAULT_PURGE_ARCHIVE_DAYS = 60;

    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final JobSearcherProperties properties;

    public VacancyMaintenanceScheduler(JobPostingManager jobPostingManager,
                                        JsPropertyManager jsPropertyManager,
                                        JobSearcherProperties properties) {
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.properties = properties;
    }

    @Scheduled(cron = "${job-searcher.vacancy-maintenance.cron:0 0 3 * * *}")
    public void runDaily() {
        JobSearcherProperties.VacancyMaintenance config = properties.getVacancyMaintenance();
        if (!config.isEnabled()) return;

        int compactDays = readDays("compact_days", DEFAULT_COMPACT_DAYS);
        LocalDateTime compactCutoff = LocalDateTime.now().minusDays(compactDays);
        Specification<JobPosting> spec = (root, query, cb) -> cb.lessThan(root.get("discoveredAt"), compactCutoff);
        int archived = jobPostingManager.compact(spec);
        log.info("VacancyMaintenance: compacted {} vacancy(ies) older than {} day(s)", archived, compactDays);

        int purgeDays = readDays("purge_archive_days", DEFAULT_PURGE_ARCHIVE_DAYS);
        LocalDateTime purgeCutoff = LocalDateTime.now().minusDays(purgeDays);
        int purged = jobPostingManager.purgeArchived(purgeCutoff);
        log.info("VacancyMaintenance: purged {} archived vacancy(ies) older than {} day(s)", purged, purgeDays);
    }

    private int readDays(String propertyKey, int defaultValue) {
        return jsPropertyManager.findById(propertyKey)
                .map(JsProperty::getValue)
                .map(v -> {
                    try {
                        int i = Integer.parseInt(v);
                        return i > 0 ? i : defaultValue;
                    } catch (NumberFormatException e) {
                        return defaultValue;
                    }
                })
                .orElse(defaultValue);
    }
}
