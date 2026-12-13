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
 * Tests VacancySpecService with all four column filters active simultaneously:
 *   - title    (include, LIKE "java")
 *   - skills   (include, LIKE "spring")
 *   - location (blacklist, NOT IN ["Warsaw"])
 *   - company  (blacklist, NOT IN ["BadCorp"])
 *
 * Scenarios:
 *   1. No filter       — all 10 records visible
 *   2. 5 all match     — 5 records that satisfy every filter → 5 returned
 *   3. 7 of 10 match   — 10 records; 3 fail different filters → 7 returned
 *
 * Failing records in scenario 3:
 *   g8  — fails title (no "java") AND skills (no "spring")
 *   g9  — fails location ("Warsaw" is blacklisted)
 *   g10 — fails company ("BadCorp" is blacklisted)
 */
@H2DataJpaTest
class GlobalFilterSpecTest {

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

    private static final List<String> TITLE_FILTER    = List.of("java");
    private static final List<String> SKILLS_FILTER   = List.of("spring");
    private static final List<String> LOCATION_FILTER = List.of("Warsaw");
    private static final List<String> COMPANY_FILTER  = List.of("BadCorp");

    private JobPosting job(String id, String title, String company, String location, String skills) {
        var j = new JobPosting();
        j.setJobId(id);
        j.setTitle(title);
        j.setCompany(company);
        j.setLocations(List.of(location));
        j.setSkillEntities(persistedSkills.resolve(skills));
        j.setDiscoveredAt(LocalDateTime.now());
        return j;
    }

    private List<JobPosting> passingRecords() {
        return List.of(
            job("g1", "Java Developer",         "TechCorp",      "Remote",     "java, spring"),
            job("g2", "Senior Java Developer",  "StartupX",      "Berlin",     "spring, java, docker"),
            job("g3", "Junior Java Developer",  "FinTech",       "Prague",     "java, spring, react"),
            job("g4", "Java Backend Developer", "CloudCo",       "Vienna",     "spring, kafka, java"),
            job("g5", "Java Engineer",          "DevShop",       "Amsterdam",  "java, spring, aws"),
            job("g6", "Java Architect",         "ConsultFirm",   "Budapest",   "java, spring, kubernetes"),
            job("g7", "Java Lead",              "DigitalAgency", "Copenhagen", "java, spring, microservices")
        );
    }

    @Test
    void noFilter_returnsAll() {
        repo.saveAll(passingRecords());
        repo.saveAll(List.of(
            job("g8",  "Python Developer", "TechCorp", "Remote", "python, django"),
            job("g9",  "Java Developer",   "TechCorp", "Warsaw", "java, spring"),
            job("g10", "Java Developer",   "BadCorp",  "Remote", "java, spring")
        ));

        assertThat(repo.findAll(svc.build(null))).hasSize(10);
    }

    @Test
    void allFilters_fiveAllMatch() {
        repo.saveAll(List.of(
            job("g1", "Java Developer",         "TechCorp", "Remote",    "java, spring"),
            job("g2", "Senior Java Developer",  "StartupX", "Berlin",    "spring, java, docker"),
            job("g3", "Junior Java Developer",  "FinTech",  "Prague",    "java, spring, react"),
            job("g4", "Java Backend Developer", "CloudCo",  "Vienna",    "spring, kafka, java"),
            job("g5", "Java Engineer",          "DevShop",  "Amsterdam", "java, spring, aws")
        ));

        var spec = svc.build(null, LOCATION_FILTER, COMPANY_FILTER, TITLE_FILTER, SKILLS_FILTER, null, null, null);

        assertThat(repo.findAll(spec)).hasSize(5);
    }

    @Test
    void allFilters_sevenOfTenMatch() {
        repo.saveAll(passingRecords());
        repo.saveAll(List.of(
            job("g8",  "Python Developer", "TechCorp", "Remote", "python, django"),
            job("g9",  "Java Developer",   "TechCorp", "Warsaw", "java, spring"),
            job("g10", "Java Developer",   "BadCorp",  "Remote", "java, spring")
        ));

        var spec = svc.build(null, LOCATION_FILTER, COMPANY_FILTER, TITLE_FILTER, SKILLS_FILTER, null, null, null);

        assertThat(repo.findAll(spec)).hasSize(7);
    }
}
