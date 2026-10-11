package com.jobsearcher.service;

import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.ArchivedJobPostingRepository;
import com.jobsearcher.repository.GeneratedCvRepository;
import com.jobsearcher.repository.JobPostingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link VacancyFilterQueryService#findSimilar} — the lookup behind the {@code
 * vacancies_find_similar} MCP tool. {@code FilterStateManager}/{@code JsPropertyManager} are passed
 * {@code null}: {@code findSimilar} never touches either (only {@code getFilteredVacancies} does).
 */
@DataJpaTest
@TestPropertySource(properties = "spring.jpa.properties.hibernate.globally_quoted_identifiers=true")
class VacancyFilterQueryServiceSimilarTest {

    @Autowired
    private JobPostingRepository jobPostingRepository;
    @Autowired
    private ArchivedJobPostingRepository archivedJobPostingRepository;
    @Autowired
    private GeneratedCvRepository generatedCvRepository;

    private VacancyFilterQueryService service() {
        JobPostingManager jobPostingManager = new JobPostingManager(jobPostingRepository, archivedJobPostingRepository, null);
        GeneratedCvManager generatedCvManager = new GeneratedCvManager(generatedCvRepository);
        return new VacancyFilterQueryService(jobPostingManager, null, null, new VacancySpecService(), generatedCvManager);
    }

    private JobPosting job(String id, String title, String company, LocalDateTime discoveredAt) {
        var j = new JobPosting();
        j.setJobId(id);
        j.setTitle(title);
        j.setCompany(company);
        j.setLocations(List.of("Remote"));
        j.setDiscoveredAt(discoveredAt);
        return j;
    }

    @Test
    void matchesBySharedTitleWordAndExcludesTheTargetItself() {
        jobPostingRepository.saveAll(List.of(
                job("t1", "Senior Java Developer", "TechCorp", LocalDateTime.now()),
                job("t2", "Java Backend Developer", "OtherCorp", LocalDateTime.now().minusHours(1)),
                job("t3", "Python Data Scientist",  "OtherCorp", LocalDateTime.now().minusHours(2))
        ));

        var result = service().findSimilar("t1", 5);

        assertThat(result).extracting(VacancyFilterQueryService.SimilarVacancy::jobId)
                .containsExactly("t2");
    }

    @Test
    void matchesByCompanyEvenWithoutTitleOverlap() {
        jobPostingRepository.saveAll(List.of(
                job("c1", "Backend Engineer", "Acme", LocalDateTime.now()),
                job("c2", "Marketing Manager", "Acme", LocalDateTime.now().minusHours(1)),
                job("c3", "Backend Engineer", "Unrelated", LocalDateTime.now().minusHours(2))
        ));

        var result = service().findSimilar("c1", 5);

        assertThat(result).extracting(VacancyFilterQueryService.SimilarVacancy::jobId)
                .containsExactlyInAnyOrder("c2", "c3");
    }

    @Test
    void ordersMostRecentlyDiscoveredFirstAndRespectsLimit() {
        jobPostingRepository.saveAll(List.of(
                job("o1", "Java Developer", "Acme", LocalDateTime.now().minusDays(5)),
                job("o2", "Java Developer", "Acme", LocalDateTime.now().minusDays(1)),
                job("o3", "Java Developer", "Acme", LocalDateTime.now())
        ));

        var result = service().findSimilar("o3", 2);

        assertThat(result).extracting(VacancyFilterQueryService.SimilarVacancy::jobId)
                .containsExactly("o2", "o1");
    }

    @Test
    void flagsReadyToAttachOnlyForAFullyRenderedOkCv() {
        jobPostingRepository.saveAll(List.of(
                job("r1", "Java Developer", "Acme", LocalDateTime.now()),
                job("r2", "Java Developer", "Acme", LocalDateTime.now().minusHours(1)),
                job("r3", "Java Developer", "Acme", LocalDateTime.now().minusHours(2)),
                job("r4", "Java Developer", "Acme", LocalDateTime.now().minusHours(3))
        ));
        GeneratedCv okWithPdf = new GeneratedCv("r2", "English", "{}", "GEMINI");
        okWithPdf.setStatus("OK");
        okWithPdf.setPdfBytes(new byte[]{1});
        generatedCvRepository.save(okWithPdf);
        GeneratedCv okNoPdf = new GeneratedCv("r3", "English", "{}", "GEMINI");
        okNoPdf.setStatus("OK");
        generatedCvRepository.save(okNoPdf);
        GeneratedCv errored = new GeneratedCv("r4", "English", null, "GEMINI");
        errored.setStatus("ERROR");
        errored.setPdfBytes(new byte[]{1});
        generatedCvRepository.save(errored);

        var result = service().findSimilar("r1", 5);

        assertThat(result).filteredOn(sv -> sv.jobId().equals("r2")).extracting(VacancyFilterQueryService.SimilarVacancy::readyToAttach)
                .containsExactly(true);
        assertThat(result).filteredOn(sv -> sv.jobId().equals("r3")).extracting(VacancyFilterQueryService.SimilarVacancy::readyToAttach)
                .containsExactly(false);
        assertThat(result).filteredOn(sv -> sv.jobId().equals("r4")).extracting(VacancyFilterQueryService.SimilarVacancy::readyToAttach)
                .containsExactly(false);
    }

    @Test
    void emptyWhenTargetJobIdIsUnknown() {
        assertThat(service().findSimilar("does-not-exist", 5)).isEmpty();
    }
}
