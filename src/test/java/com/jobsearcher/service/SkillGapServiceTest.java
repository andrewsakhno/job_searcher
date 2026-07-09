package com.jobsearcher.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SkillGapServiceTest {

    private final SkillGapService service = new SkillGapService();

    @Test
    void collapsesSuffixedTokensIntoOneCount() {
        var result = service.compute(List.of("java", "java:advanced", "java:nth", "Java"), "");

        assertThat(result.missing()).hasSize(1);
        assertThat(result.missing().get(0).skill()).isEqualTo("java");
        assertThat(result.missing().get(0).count()).isEqualTo(4);
        assertThat(result.covered()).isEmpty();
    }

    @Test
    void candidateSkillMatchIsCaseInsensitive() {
        var result = service.compute(List.of("Spring", "spring:intermediate", "Docker"), "SPRING");

        assertThat(result.covered()).extracting("skill").containsExactly("spring");
        assertThat(result.missing()).extracting("skill").containsExactly("docker");
    }

    @Test
    void emptyCandidateSkillsMeansEverythingIsMissing() {
        var result = service.compute(List.of("java", "docker", "docker"), null);

        assertThat(result.covered()).isEmpty();
        assertThat(result.missing()).extracting("skill").containsExactlyInAnyOrder("java", "docker");
    }

    @Test
    void missingSortedByCountDescending() {
        var result = service.compute(List.of("java", "docker", "docker", "docker", "kotlin", "kotlin"), "");

        assertThat(result.missing()).extracting("skill").containsExactly("docker", "kotlin", "java");
    }
}
