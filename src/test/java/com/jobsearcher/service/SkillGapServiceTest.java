package com.jobsearcher.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SkillGapServiceTest {

    private final SkillGapService service = new SkillGapService();

    private static SkillGapService.SkillOccurrence occ(String skill) {
        return new SkillGapService.SkillOccurrence(skill, "Title for " + skill, "Description for " + skill);
    }

    @Test
    void collapsesSuffixedTokensIntoOneCount() {
        var result = service.compute(List.of(
                occ("java"), occ("java:advanced"), occ("java:nth"), occ("Java")), List.of());

        assertThat(result.missing()).hasSize(1);
        assertThat(result.missing().get(0).skill()).isEqualTo("java");
        assertThat(result.missing().get(0).count()).isEqualTo(4);
        assertThat(result.covered()).isEmpty();
    }

    @Test
    void candidateSkillMatchIsCaseInsensitive() {
        var result = service.compute(List.of(
                occ("Spring"), occ("spring:intermediate"), occ("Docker")), List.of("SPRING"));

        assertThat(result.covered()).extracting("skill").containsExactly("spring");
        assertThat(result.missing()).extracting("skill").containsExactly("docker");
    }

    @Test
    void emptyCandidateSkillsMeansEverythingIsMissing() {
        var result = service.compute(List.of(occ("java"), occ("docker"), occ("docker")), null);

        assertThat(result.covered()).isEmpty();
        assertThat(result.missing()).extracting("skill").containsExactlyInAnyOrder("java", "docker");
    }

    @Test
    void missingSortedByCountDescending() {
        var result = service.compute(List.of(
                occ("java"), occ("docker"), occ("docker"),
                occ("docker"), occ("kotlin"), occ("kotlin")), List.of());

        assertThat(result.missing()).extracting("skill").containsExactly("docker", "kotlin", "java");
    }

    @Test
    void jobTitleAndDescriptionComeFromTheFirstOccurrenceInInputOrder() {
        var result = service.compute(List.of(
                new SkillGapService.SkillOccurrence("java", "Newest posting", "Newest description"),
                new SkillGapService.SkillOccurrence("java", "Older posting", "Older description"),
                new SkillGapService.SkillOccurrence("java:advanced", "Older posting", "Older description")), List.of());

        assertThat(result.missing().get(0).jobTitle()).isEqualTo("Newest posting");
        assertThat(result.missing().get(0).jobDescription()).isEqualTo("Newest description");
    }

    @Test
    void jobTitleIsNullWhenOccurrenceCarriesNone() {
        var result = service.compute(List.of(new SkillGapService.SkillOccurrence("java", null, null)), List.of());

        assertThat(result.missing().get(0).jobTitle()).isNull();
        assertThat(result.missing().get(0).jobDescription()).isNull();
    }
}
