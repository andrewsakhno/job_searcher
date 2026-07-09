package com.jobsearcher.web;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.SkillGapService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

@Controller
public class ProfileController {

    private static final String PROFILE_TEXT_KEY = "candidate_profile_text";
    private static final String SKILLS_KEY = "candidate_skills";

    private final JsPropertyManager jsPropertyManager;
    private final JobPostingManager jobPostingManager;
    private final SkillGapService skillGapService;

    public ProfileController(JsPropertyManager jsPropertyManager,
                              JobPostingManager jobPostingManager,
                              SkillGapService skillGapService) {
        this.jsPropertyManager = jsPropertyManager;
        this.jobPostingManager = jobPostingManager;
        this.skillGapService = skillGapService;
    }

    @GetMapping("/profile")
    public String profilePage() {
        return "profile";
    }

    @GetMapping("/api/profile")
    public ResponseEntity<?> getProfile() {
        String profileText = jsPropertyManager.findById(PROFILE_TEXT_KEY).map(JsProperty::getValue).orElse("");
        String skills = jsPropertyManager.findById(SKILLS_KEY).map(JsProperty::getValue).orElse("");
        return ResponseEntity.ok(Map.of("profileText", profileText, "skills", skills));
    }

    @PutMapping("/api/profile")
    public ResponseEntity<Void> saveProfile(@RequestBody Map<String, String> body) {
        jsPropertyManager.save(new JsProperty(PROFILE_TEXT_KEY, body.getOrDefault("profileText", "")));
        jsPropertyManager.save(new JsProperty(SKILLS_KEY, body.getOrDefault("skills", "")));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/skills/gap")
    public ResponseEntity<?> getSkillGap() {
        String skills = jsPropertyManager.findById(SKILLS_KEY).map(JsProperty::getValue).orElse("");
        SkillGapService.GapResult result = skillGapService.compute(jobPostingManager.findActiveSkillTokens(), skills);
        return ResponseEntity.ok(Map.of("missing", result.missing(), "covered", result.covered()));
    }
}
