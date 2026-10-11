package com.jobsearcher.service;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * Auto-clears the "recommended" flag once it is older than the Android-configured number of days,
 * so stale recommendations stop crowding out the rest of the list. The day count lives in the
 * {@code recommended_expiry_days} {@link JsProperty}; Android pushes it on every sync
 * ({@link #applyConfiguredDays}), which re-runs the job immediately when the value changed, and a
 * periodic run covers flags that simply aged out.
 */
@Service
public class RecommendedExpiryService {

    private static final Logger log = LoggerFactory.getLogger(RecommendedExpiryService.class);
    static final String PROP_EXPIRY_DAYS = "recommended_expiry_days";
    public static final int DEFAULT_EXPIRY_DAYS = 3;
    private static final long RUN_INTERVAL_MILLIS = 4L * 60 * 60 * 1000;
    private static final long INITIAL_DELAY_MILLIS = 2L * 60 * 1000;

    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;

    public RecommendedExpiryService(JobPostingManager jobPostingManager, JsPropertyManager jsPropertyManager) {
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
    }

    /** Stores the device-supplied setting; runs the job right away only if it actually changed. */
    public void applyConfiguredDays(Integer days) {
        if (days == null || days <= 0) return;
        if (days == currentDays()) return;
        jsPropertyManager.save(new JsProperty(PROP_EXPIRY_DAYS, String.valueOf(days)));
        log.info("RecommendedExpiry: setting changed to {} day(s), running job", days);
        expireStale();
    }

    @Scheduled(fixedDelay = RUN_INTERVAL_MILLIS, initialDelay = INITIAL_DELAY_MILLIS)
    public void runPeriodically() {
        expireStale();
    }

    /** Returns how many vacancies were un-recommended. */
    public synchronized int expireStale() {
        int days = currentDays();
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime cutoff = now.minusDays(days);
        int cleared = 0;
        for (JobPosting job : jobPostingManager.findRecommended()) {
            LocalDateTime flaggedAt = job.getRecommendedAt();
            if (flaggedAt == null) {
                // Flagged before recommended_at existed: start its clock now rather than clearing it blind.
                job.setRecommendedAt(now);
                jobPostingManager.save(job);
                continue;
            }
            if (flaggedAt.isBefore(cutoff)) {
                job.setRecommended(false);
                job.setLastModifiedAt(now);
                jobPostingManager.save(job);
                cleared++;
            }
        }
        if (cleared > 0) log.info("RecommendedExpiry: cleared {} vacancy(ies) recommended more than {} day(s) ago", cleared, days);
        return cleared;
    }

    private int currentDays() {
        return jsPropertyManager.findById(PROP_EXPIRY_DAYS)
                .map(JsProperty::getValue)
                .map(v -> {
                    try {
                        int i = Integer.parseInt(v);
                        return i > 0 ? i : DEFAULT_EXPIRY_DAYS;
                    } catch (NumberFormatException e) {
                        return DEFAULT_EXPIRY_DAYS;
                    }
                })
                .orElse(DEFAULT_EXPIRY_DAYS);
    }
}
