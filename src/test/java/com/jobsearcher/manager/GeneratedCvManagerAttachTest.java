package com.jobsearcher.manager;

import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.repository.GeneratedCvRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.TestPropertySource;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link GeneratedCvManager#attachExistingCv} — the DB-copy step behind {@code
 * cv_attach_to_vacancy} / {@code POST /api/cv-generate/attach}.
 */
@DataJpaTest
@TestPropertySource(properties = "spring.jpa.properties.hibernate.globally_quoted_identifiers=true")
class GeneratedCvManagerAttachTest {

    @Autowired
    private GeneratedCvRepository repository;

    private GeneratedCvManager manager() {
        return new GeneratedCvManager(repository);
    }

    private GeneratedCv save(String jobId, String status, byte[] pdf) {
        GeneratedCv cv = new GeneratedCv(jobId, "English", "{\"name\":\"Alice\",\"vacancy_title\":\"Java Dev\"}", "GEMINI");
        cv.setStatus(status);
        cv.setHtmlText("<html>cv</html>");
        cv.setPdfBytes(pdf);
        cv.setAtsWarning(null);
        return repository.save(cv);
    }

    @Test
    void copiesContentLanguageProviderAndRenderedArtifactsOntoNewTarget() {
        save("source-1", "OK", new byte[]{1, 2, 3});

        Optional<GeneratedCv> result = manager().attachExistingCv("target-1", "source-1");

        assertThat(result).isPresent();
        GeneratedCv target = repository.findByJobId("target-1").orElseThrow();
        assertThat(target.getContentJson()).isEqualTo("{\"name\":\"Alice\",\"vacancy_title\":\"Java Dev\"}");
        assertThat(target.getLanguage()).isEqualTo("English");
        assertThat(target.getProvider()).isEqualTo("GEMINI");
        assertThat(target.getStatus()).isEqualTo("OK");
        assertThat(target.getHtmlText()).isEqualTo("<html>cv</html>");
        assertThat(target.getPdfBytes()).containsExactly(1, 2, 3);
    }

    @Test
    void overwritesAnExistingTargetRowInPlace() {
        save("source-2", "OK", new byte[]{9});
        GeneratedCv existingTarget = new GeneratedCv("target-2", "French", "{\"old\":true}", "OLLAMA");
        existingTarget.setStatus("ERROR");
        existingTarget.setPendingClarifications("[{\"question\":\"old?\"}]");
        repository.save(existingTarget);

        manager().attachExistingCv("target-2", "source-2");

        GeneratedCv target = repository.findByJobId("target-2").orElseThrow();
        assertThat(target.getContentJson()).contains("Alice");
        assertThat(target.getStatus()).isEqualTo("OK");
        assertThat(target.getPendingClarifications()).isNull();
        assertThat(repository.count()).isEqualTo(2); // no duplicate row created
    }

    @Test
    void emptyWhenSourceHasNoGeneratedCv() {
        Optional<GeneratedCv> result = manager().attachExistingCv("target-3", "nonexistent-source");

        assertThat(result).isEmpty();
        assertThat(repository.findByJobId("target-3")).isEmpty();
    }
}
