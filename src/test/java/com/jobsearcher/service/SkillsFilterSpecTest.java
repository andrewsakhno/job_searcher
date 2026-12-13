package com.jobsearcher.service;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.JobPostingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.jobsearcher.H2DataJpaTest;
import com.jobsearcher.PersistedSkills;
import com.jobsearcher.repository.SkillRepository;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests VacancySpecService skills filter (selectedSkills — comma-token LIKE include).
 *
 * The spec normalises the skills column: wraps with commas, removes spaces around separators,
 * then matches LIKE "%,skill,%" so only whole tokens match (e.g. "spring" does NOT match "springframework").
 *
 * Scenarios:
 *   1. No filter       — all records visible
 *   2. 5 all match     — 5 records, all have "spring" in skills  → 5 returned
 *   3. 7 of 10 match   — 10 records, 7 with "spring", 3 without → 7 returned
 */
@H2DataJpaTest
class SkillsFilterSpecTest {

    @Autowired
    private JobPostingRepository repo;

    @Autowired
    private SkillRepository skillRepository;

    private PersistedSkills persistedSkills;

    @org.junit.jupiter.api.BeforeEach
    void initSkills() {
        persistedSkills = new PersistedSkills(skillRepository);
    }

    private final VacancySpecService svc = new VacancySpecService();

    private JobPosting job(String id, String skills) {
        var j = new JobPosting();
        j.setJobId(id);
        j.setTitle("Developer");
        j.setCompany("TestCorp");
        j.setLocations(List.of("Remote"));
        j.setSkillEntities(persistedSkills.resolve(skills));
        j.setDiscoveredAt(LocalDateTime.now());
        return j;
    }

    @Test
    void noFilter_returnsAll() {
        repo.saveAll(List.of(
            job("s1", "java, spring"),
            job("s2", "python, django"),
            job("s3", "go, gin"),
            job("s4", "typescript, react"),
            job("s5", "rust, tokio")
        ));

        assertThat(repo.findAll(svc.build(null))).hasSize(5);
    }

    @Test
    void includeSkillsFilter_fiveAllMatch() {
        repo.saveAll(List.of(
            job("s1", "java, spring"),
            job("s2", "spring, docker"),
            job("s3", "java, spring, kafka"),
            job("s4", "spring, kubernetes"),
            job("s5", "spring, react, java")
        ));

        var spec = svc.build(null, null, null, null, List.of("spring"), null, null, null);

        assertThat(repo.findAll(spec)).hasSize(5);
    }

    @Test
    void includeSkillsFilter_sevenOfTenMatch() {
        repo.saveAll(List.of(
            job("s1",  "java, spring"),
            job("s2",  "spring, docker"),
            job("s3",  "java, spring, kafka"),
            job("s4",  "spring, kubernetes"),
            job("s5",  "spring, react, java"),
            job("s6",  "java, spring, aws"),
            job("s7",  "spring, microservices"),
            job("s8",  "python, django"),
            job("s9",  "go, gin, grpc"),
            job("s10", "typescript, react, node")
        ));

        var spec = svc.build(null, null, null, null, List.of("spring"), null, null, null);

        assertThat(repo.findAll(spec)).hasSize(7);
    }
}
