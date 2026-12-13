package com.jobsearcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.SpringApplication;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Manual local launcher, not a unit test: boots the full app on port 8080 against the real Postgres at
 * localhost:5432, with schedulers (scrapers, sync) that write to it. Excluded from {@code mvn test};
 * run it explicitly with {@code -DlocalStart=true}.
 */
@EnabledIfSystemProperty(named = JobSearcherApplicationTests.LOCAL_START_PROPERTY, matches = "true")
class JobSearcherApplicationTests {

    static final String LOCAL_START_PROPERTY = "localStart";

    @Test
    void localStart() {
        var context = SpringApplication.run(JobSearcherApplication.class);
        assertNotNull(context);
    }
}
