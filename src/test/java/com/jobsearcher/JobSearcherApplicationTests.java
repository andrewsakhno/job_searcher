package com.jobsearcher;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
class JobSearcherApplicationTests {

    @Test
    void localStart() {
        // Start the Spring Boot application context
        var context = SpringApplication.run(JobSearcherApplication.class);
        // Assert that the context is loaded successfully
        assertNotNull(context);
    }

}
