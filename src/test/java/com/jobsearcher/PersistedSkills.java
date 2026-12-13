package com.jobsearcher;

import com.jobsearcher.model.Skill;
import com.jobsearcher.repository.SkillRepository;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Test helper: turns a skills CSV into persisted {@link Skill} entities (find-or-create by name), for
 * {@code JobPosting#setSkillEntities}. {@code JobPosting#setSkills(String)} builds transient skills,
 * which a direct {@code save()} rejects with {@code TransientObjectException}.
 */
public final class PersistedSkills {

    private static final String CSV_SEPARATOR = ",";

    private final SkillRepository skillRepository;

    public PersistedSkills(SkillRepository skillRepository) {
        this.skillRepository = skillRepository;
    }

    public List<Skill> resolve(String csv) {
        if (csv == null || csv.isBlank()) {
            return new ArrayList<>();
        }
        return Arrays.stream(csv.split(CSV_SEPARATOR))
                .map(String::trim)
                .filter(name -> !name.isBlank())
                .map(name -> skillRepository.findByNameIgnoreCase(name)
                        .orElseGet(() -> skillRepository.save(new Skill(name))))
                .collect(Collectors.toCollection(ArrayList::new));
    }
}
