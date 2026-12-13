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
 * Tests VacancySpecService location filter (selectedLocations — blacklist, NOT IN).
 *
 * Records whose location IS in the selected list are excluded; others pass through.
 *
 * Scenarios:
 *   1. No filter           — all records visible
 *   2. 5 records visible   — 8 records in DB; filter blacklists 3 locations → 5 pass
 *   3. 7 of 10 pass        — 10 records; filter blacklists 3 locations → 7 pass
 */
@H2DataJpaTest
class LocationFilterSpecTest {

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

    private JobPosting job(String id, String location) {
        var j = new JobPosting();
        j.setJobId(id);
        j.setTitle("Java Developer");
        j.setCompany("TestCorp");
        j.setLocations(List.of(location));
        j.setSkillEntities(persistedSkills.resolve("java"));
        j.setDiscoveredAt(LocalDateTime.now());
        return j;
    }

    @Test
    void noFilter_returnsAll() {
        repo.saveAll(List.of(
            job("l1", "Remote"),
            job("l2", "Berlin"),
            job("l3", "Prague"),
            job("l4", "Vienna"),
            job("l5", "Amsterdam")
        ));

        assertThat(repo.findAll(svc.build(null))).hasSize(5);
    }

    @Test
    void locationBlacklist_fivePassFilter() {
        repo.saveAll(List.of(
            job("l1", "Remote"),
            job("l2", "Berlin"),
            job("l3", "Prague"),
            job("l4", "Vienna"),
            job("l5", "Amsterdam"),
            job("l6", "Warsaw"),
            job("l7", "Krakow"),
            job("l8", "Gdansk")
        ));

        var spec = svc.build(null, List.of("Warsaw", "Krakow", "Gdansk"), null, null, null, null, null, null);

        assertThat(repo.findAll(spec)).hasSize(5);
    }

    @Test
    void locationBlacklist_sevenOfTenPass() {
        repo.saveAll(List.of(
            job("l1",  "Remote"),
            job("l2",  "Berlin"),
            job("l3",  "Prague"),
            job("l4",  "Vienna"),
            job("l5",  "Amsterdam"),
            job("l6",  "Budapest"),
            job("l7",  "Copenhagen"),
            job("l8",  "Warsaw"),
            job("l9",  "Krakow"),
            job("l10", "Gdansk")
        ));

        var spec = svc.build(null, List.of("Warsaw", "Krakow", "Gdansk"), null, null, null, null, null, null);

        assertThat(repo.findAll(spec)).hasSize(7);
    }
}
