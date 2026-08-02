package com.jobsearcher.web;

import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.SkillGapService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@Controller
public class ProfileController {

    private static final Logger log = LoggerFactory.getLogger(ProfileController.class);

    private static final String PROFILE_TEXT_KEY = "candidate_profile_text";
    private static final String SKILLS_KEY = "candidate_skills";

    private final JsPropertyManager jsPropertyManager;
    private final JobPostingManager jobPostingManager;
    private final KnowledgeBankManager knowledgeBankManager;
    private final SkillGapService skillGapService;
    private final DefaultValuesConfig defaultValuesConfig;

    public ProfileController(JsPropertyManager jsPropertyManager,
                              JobPostingManager jobPostingManager,
                              KnowledgeBankManager knowledgeBankManager,
                              SkillGapService skillGapService,
                              DefaultValuesConfig defaultValuesConfig) {
        this.jsPropertyManager = jsPropertyManager;
        this.jobPostingManager = jobPostingManager;
        this.knowledgeBankManager = knowledgeBankManager;
        this.skillGapService = skillGapService;
        this.defaultValuesConfig = defaultValuesConfig;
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
        if (body.containsKey("skills")) {
            jsPropertyManager.save(new JsProperty(SKILLS_KEY, body.get("skills")));
        }
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the master-CV textarea — the `default-values.yml` text. */
    @GetMapping("/api/profile/default")
    public ResponseEntity<Map<String, String>> getProfileDefault() {
        return ResponseEntity.ok(Map.of("profileText", defaultValuesConfig.getCandidateProfileText()));
    }

    /**
     * Extracts the plain text of an uploaded CV PDF (PDFBox) and returns it for the `/profile`
     * textarea — nothing is saved here; the user reviews the text and hits Save.
     */
    @PostMapping("/api/profile/import-cv")
    public ResponseEntity<?> importCvPdf(@RequestParam("file") MultipartFile file) {
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "File is empty"));
        }
        try (PDDocument document = PDDocument.load(file.getInputStream())) {
            String text = new PDFTextStripper().getText(document);
            log.info("Imported CV PDF '{}': {} pages, {} chars", file.getOriginalFilename(),
                    document.getNumberOfPages(), text.length());
            return ResponseEntity.ok(Map.of("text", text));
        } catch (Exception e) {
            log.warn("Failed to parse uploaded CV PDF '{}': {}", file.getOriginalFilename(), e.getMessage());
            return ResponseEntity.badRequest().body(Map.of("error", "Failed to parse PDF: " + e.getMessage()));
        }
    }

    /** Full known-skills list — fetched once by the Master CV textarea to power its '&'-triggered autocomplete. */
    @GetMapping("/api/skills/all")
    public ResponseEntity<?> getAllSkills() {
        return ResponseEntity.ok(Map.of("skills", knowledgeBankManager.findDistinctSkillNames()));
    }

    @GetMapping("/api/skills/gap")
    public ResponseEntity<?> getSkillGap() {
        String skills = jsPropertyManager.findById(SKILLS_KEY).map(JsProperty::getValue).orElse("");
        SkillGapService.GapResult result = skillGapService.compute(jobPostingManager.findActiveSkillOccurrences(), skills);
        return ResponseEntity.ok(Map.of("missing", result.missing(), "covered", result.covered()));
    }
}
