package com.jobsearcher.web;

import com.jobsearcher.manager.SkillManager;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Backs the vacancies-page skill modal's "Not a skill" button — see {@code JobPostingRepository#updateSkillsIfMissing}. */
@RestController
@RequestMapping("/api/skills")
public class SkillController {

    private final SkillManager skillManager;

    public SkillController(SkillManager skillManager) {
        this.skillManager = skillManager;
    }

    /** Whether {@code name} is a real vocabulary row (as opposed to a role-shaped badge with no {@code skills} row), and its current {@code not_skill} flag. */
    @GetMapping("/lookup")
    public Map<String, Object> lookup(@RequestParam String name) {
        return skillManager.findByNameIgnoreCase(name)
                .map(s -> Map.<String, Object>of("exists", true, "notSkill", s.isNotSkill()))
                .orElse(Map.of("exists", false, "notSkill", false));
    }

    @PostMapping("/not-skill")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markNotSkill(@RequestParam String name) {
        if (!skillManager.markNotSkill(name)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No skill named: " + name);
        }
    }
}
