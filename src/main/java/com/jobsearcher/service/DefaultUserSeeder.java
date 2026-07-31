package com.jobsearcher.service;

import com.jobsearcher.manager.UserManager;
import com.jobsearcher.model.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * {@code ApplicationRunner} that guarantees exactly one {@code users} row exists at startup, so the
 * per-user Gmail-sync data ({@code user_gmail_credentials}, {@code gmail_seen_messages}) has a real
 * owning row — keyed by {@link User#getId()}'s auto-increment integer PK — to point at.
 *
 * <p>Idempotent by the same pattern as {@code NoFluffJobsLocationMapInitializer}, but keyed on
 * <em>presence of any row</em> rather than a specific id: since {@link User#getId()} is now a
 * DB-assigned {@code Long} (no longer forced to {@code DefaultUser.ID}), the seeder can't check for a
 * known id — it checks {@link UserManager#count()} {@code == 0} and inserts one row (letting the id
 * auto-generate) only when the table is empty. Seeds exactly once and is a pure no-op on every
 * subsequent restart. The {@code users} table itself is auto-created by Hibernate {@code ddl-auto:
 * update} (see {@code application-*.yml}).
 */
@Component
public class DefaultUserSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DefaultUserSeeder.class);

    private final UserManager userManager;

    public DefaultUserSeeder(UserManager userManager) {
        this.userManager = userManager;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (userManager.count() > 0) {
            return;
        }
        User seeded = userManager.save(new User(LocalDateTime.now()));
        log.info("Default user seeded: users row created with id {}", seeded.getId());
    }
}
