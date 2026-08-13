package com.jobsearcher.manager;

import com.jobsearcher.model.Skill;
import com.jobsearcher.repository.SkillRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
@Transactional
public class SkillManager {

    private final SkillRepository repository;

    public SkillManager(SkillRepository repository) {
        this.repository = repository;
    }

    public Optional<Skill> findByNameIgnoreCase(String name) {
        return repository.findByNameIgnoreCase(name);
    }

    /** Flags an existing skill row as not-a-skill (see {@code JobPostingRepository#updateSkillsIfMissing}). Returns false if no row matches {@code name}. */
    public boolean markNotSkill(String name) {
        Optional<Skill> skill = repository.findByNameIgnoreCase(name);
        if (skill.isEmpty()) return false;
        Skill s = skill.get();
        s.setNotSkill(true);
        repository.save(s);
        return true;
    }
}
