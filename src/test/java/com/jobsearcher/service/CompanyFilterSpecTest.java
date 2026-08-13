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
 * Tests VacancySpecService company filter (selectedCompanies — blacklist, NOT IN).
 *
 * Records whose company IS in the selected list are excluded; others pass through.
 *
 * Scenarios:
 *   1. No filter           — all records visible
 *   2. 5 records visible   — 8 records in DB; filter blacklists 3 companies → 5 pass
 *   3. 7 of 10 pass        — 10 records; filter blacklists 3 companies → 7 pass
 */
@DataJpaTest
@TestPropertySource(properties = "spring.jpa.properties.hibernate.globally_quoted_identifiers=true")
class CompanyFilterSpecTest {

    @Autowired
    private JobPostingRepository repo;

    private final VacancySpecService svc = new VacancySpecService();

    private JobPosting job(String id, String company) {
        var j = new JobPosting();
        j.setJobId(id);
        j.setTitle("Java Developer");
        j.setCompany(company);
        j.setLocations(List.of("Remote"));
        j.setSkills("java");
        j.setDiscoveredAt(LocalDateTime.now());
        return j;
    }

    @Test
    void noFilter_returnsAll() {
        repo.saveAll(List.of(
            job("c1", "TechCorp"),
            job("c2", "StartupX"),
            job("c3", "FinTech"),
            job("c4", "CloudCo"),
            job("c5", "DevShop")
        ));

        assertThat(repo.findAll(svc.build(null))).hasSize(5);
    }

    @Test
    void companyBlacklist_fivePassFilter() {
        repo.saveAll(List.of(
            job("c1", "TechCorp"),
            job("c2", "StartupX"),
            job("c3", "FinTech"),
            job("c4", "CloudCo"),
            job("c5", "DevShop"),
            job("c6", "BadCorp"),
            job("c7", "SkipInc"),
            job("c8", "NoHireLtd")
        ));

        var spec = svc.build(null, null, List.of("BadCorp", "SkipInc", "NoHireLtd"), null, null, null, null, null);

        assertThat(repo.findAll(spec)).hasSize(5);
    }

    @Test
    void companyBlacklist_sevenOfTenPass() {
        repo.saveAll(List.of(
            job("c1",  "TechCorp"),
            job("c2",  "StartupX"),
            job("c3",  "FinTech"),
            job("c4",  "CloudCo"),
            job("c5",  "DevShop"),
            job("c6",  "ConsultFirm"),
            job("c7",  "DigitalAgency"),
            job("c8",  "BadCorp"),
            job("c9",  "SkipInc"),
            job("c10", "NoHireLtd")
        ));

        var spec = svc.build(null, null, List.of("BadCorp", "SkipInc", "NoHireLtd"), null, null, null, null, null);

        assertThat(repo.findAll(spec)).hasSize(7);
    }
}
