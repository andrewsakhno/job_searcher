package com.jobsearcher.service;

import com.jobsearcher.manager.GeneratedCoverLetterManager;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.MarkupManager;
import com.jobsearcher.model.GeneratedCoverLetter;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.Markup;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Flattens whatever is already known about one vacancy (tailored CV, tailored cover letter, the
 * posting itself) into a flat list of copy/paste-ready {@link DataBlock}s for the Chrome extension's
 * side panel — the extension never sees {@link CvDocument}/{@link CoverLetterDocument}'s nested shape,
 * only {@code {key, label, value, group}}, so the panel stays a dumb renderer.
 */
@Service
public class ExtensionDataService {

    public record DataBlock(String key, String label, String value, String group) {}

    private final JobPostingManager jobPostingManager;
    private final GeneratedCvManager generatedCvManager;
    private final GeneratedCoverLetterManager generatedCoverLetterManager;
    private final CvGenerationService cvGenerationService;
    private final CoverLetterGenerationService coverLetterGenerationService;
    private final MarkupManager markupManager;

    public ExtensionDataService(JobPostingManager jobPostingManager,
                                 GeneratedCvManager generatedCvManager,
                                 GeneratedCoverLetterManager generatedCoverLetterManager,
                                 CvGenerationService cvGenerationService,
                                 CoverLetterGenerationService coverLetterGenerationService,
                                 MarkupManager markupManager) {
        this.jobPostingManager = jobPostingManager;
        this.generatedCvManager = generatedCvManager;
        this.generatedCoverLetterManager = generatedCoverLetterManager;
        this.cvGenerationService = cvGenerationService;
        this.coverLetterGenerationService = coverLetterGenerationService;
        this.markupManager = markupManager;
    }

    public List<DataBlock> buildBlocks(String jobId) {
        List<DataBlock> blocks = new ArrayList<>();

        jobPostingManager.findByJobId(jobId).ifPresent(job -> addVacancyBlocks(blocks, job));

        generatedCvManager.findByJobId(jobId)
                .filter(cv -> "OK".equals(cv.getStatus()) || cv.getStatus() == null)
                .ifPresent(cv -> addCvBlocks(blocks, cv));

        generatedCoverLetterManager.findByJobId(jobId)
                .filter(cl -> "OK".equals(cl.getStatus()) || cl.getStatus() == null)
                .ifPresent(cl -> addCoverLetterBlocks(blocks, cl));

        addMarkupBlocks(blocks);

        return blocks;
    }

    /** Candidate-authored free-text snippets (Profile page's "Markup" tab) — a catch-all for page fields none of the fixed blocks above cover. */
    private void addMarkupBlocks(List<DataBlock> blocks) {
        for (Markup markup : markupManager.findAll()) {
            add(blocks, "markup." + markup.getId(), markup.getName(), markupManager.resolveMarkup(markup), "Markup");
        }
    }

    private void addVacancyBlocks(List<DataBlock> blocks, JobPosting job) {
        add(blocks, "vacancy.title", "Vacancy title", job.getTitle(), "Vacancy");
        add(blocks, "vacancy.company", "Company", job.getCompany(), "Vacancy");
    }

    private void addCvBlocks(List<DataBlock> blocks, GeneratedCv cv) {
        CvDocument doc;
        try {
            doc = cvGenerationService.parse(cv.getContentJson());
        } catch (Exception e) {
            return;
        }
        add(blocks, "cv.name", "Full name", doc.name(), "CV");
        add(blocks, "cv.title", "Professional title", doc.title(), "CV");
        add(blocks, "cv.contacts", "Contacts", doc.contacts(), "CV");
        add(blocks, "cv.summary", "Summary", doc.summary(), "CV");

        if (doc.skills() != null) {
            String skillsText = doc.skills().stream()
                    .map(g -> (g.category() == null ? "" : g.category() + ": ") + g.items())
                    .reduce((a, b) -> a + "\n" + b)
                    .orElse(null);
            add(blocks, "cv.skills", "Skills", skillsText, "CV");
        }

        if (doc.experience() != null) {
            for (int i = 0; i < doc.experience().size(); i++) {
                var exp = doc.experience().get(i);
                String header = Stream.of(exp.period(), exp.company(), exp.role())
                        .filter(s -> s != null && !s.isBlank())
                        .reduce((a, b) -> a + " — " + b)
                        .orElse("");
                String bullets = exp.bullets() == null ? "" : String.join("\n", exp.bullets());
                String value = (header.isBlank() ? "" : header + "\n") + bullets;
                add(blocks, "cv.experience." + i, "Experience: " + nonBlank(exp.company()), value.trim(), "CV");
            }
        }

        if (doc.education() != null) {
            add(blocks, "cv.education", "Education", String.join("\n", doc.education()), "CV");
        }
    }

    private void addCoverLetterBlocks(List<DataBlock> blocks, GeneratedCoverLetter cl) {
        CoverLetterDocument doc;
        try {
            doc = coverLetterGenerationService.parse(cl.getContentJson());
        } catch (Exception e) {
            return;
        }
        add(blocks, "coverLetter.greeting", "Cover letter: greeting", doc.greeting(), "Cover letter");
        if (doc.body() != null) {
            add(blocks, "coverLetter.body", "Cover letter: body", String.join("\n\n", doc.body()), "Cover letter");
        }
        add(blocks, "coverLetter.closing", "Cover letter: closing", doc.closing(), "Cover letter");
        add(blocks, "coverLetter.signature", "Cover letter: signature", doc.signature(), "Cover letter");
    }

    private void add(List<DataBlock> blocks, String key, String label, String value, String group) {
        if (value == null || value.isBlank()) return;
        blocks.add(new DataBlock(key, label, value, group));
    }

    private String nonBlank(String s) {
        return s == null ? "" : s;
    }
}
