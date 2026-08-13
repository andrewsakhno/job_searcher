package com.jobsearcher.service;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.JobPostingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests VacancySpecService title filter (selectedTitleFilters — include LIKE).
 *
 * Scenarios:
 *   1. No filter       — all records visible
 *   2. 5 all match     — 5 records, all contain "java" in title → 5 returned
 *   3. 7 of 10 match   — 10 records, 7 with "java", 3 without  → 7 returned
 */
@DataJpaTest
@TestPropertySource(properties = "spring.jpa.properties.hibernate.globally_quoted_identifiers=true")
class TitleFilterSpecTest {

    @Autowired
    private JobPostingRepository repo;

    private final VacancySpecService svc = new VacancySpecService();

    private JobPosting job(String id, String title) {
        var j = new JobPosting();
        j.setJobId(id);
        j.setTitle(title);
        j.setCompany("TestCorp");
        j.setLocations(List.of("Remote"));
        j.setSkills("java");
        j.setDiscoveredAt(LocalDateTime.now());
        return j;
    }

    @Test
    void noFilter_returnsAll() {
        repo.saveAll(List.of(
            job("t1", "Java Developer"),
            job("t2", "Python Developer"),
            job("t3", "Go Engineer"),
            job("t4", "DevOps Specialist"),
            job("t5", "SRE Engineer")
        ));

        assertThat(repo.findAll(svc.build(null))).hasSize(5);
    }

    @Test
    void includeTitleFilter_fiveAllMatch() {
        repo.saveAll(List.of(
            job("t1", "Java Developer"),
            job("t2", "Senior Java Developer"),
            job("t3", "Junior Java Developer"),
            job("t4", "Java Backend Developer"),
            job("t5", "Java Architect")
        ));

        var spec = svc.build(null, null, null, List.of("java"), null, null, null, null);

        assertThat(repo.findAll(spec)).hasSize(5);
    }

    @Test
    void includeTitleFilter_sevenOfTenMatch() {
        repo.saveAll(List.of(
            job("t1",  "Java Developer"),
            job("t2",  "Senior Java Engineer"),
            job("t3",  "Junior Java Developer"),
            job("t4",  "Java Backend Developer"),
            job("t5",  "Java Architect"),
            job("t6",  "Java Spring Developer"),
            job("t7",  "Java Fullstack Engineer"),
            job("t8",  "Python Developer"),
            job("t9",  "Go Engineer"),
            job("t10", "DevOps Specialist")
        ));

        var spec = svc.build(null, null, null, List.of("java"), null, null, null, null);

        assertThat(repo.findAll(spec)).hasSize(7);
    }
}
