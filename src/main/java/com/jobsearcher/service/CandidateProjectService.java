package com.jobsearcher.service;

import com.jobsearcher.manager.CandidateProjectManager;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maintains {@code candidate_projects} — a cache of every distinct project/work-experience entry
 * found in the MASTER CV ({@link CvGenerationService#getMasterCv()}), used to back an explicit
 * "Project" dropdown on the Knowledge Bank UI instead of free-text guessing (see
 * {@link com.jobsearcher.model.CandidateProject}).
 *
 * <p>Project boundaries are marked explicitly in the master CV text with
 * {@code <project name="...">...</project>} tags (see {@code candidate_profile_text} in
 * {@code default-values.yml} for the convention) — the candidate wraps each employer, contract, or
 * standalone project in one of these tags. Extraction is therefore a cheap, deterministic regex
 * scan of the {@code name} attributes ({@link #PROJECT_TAG}), not an LLM call: it's re-run on every
 * {@code GET /api/candidate-projects} ({@link #ensureParsed()}) and only writes to the DB when the
 * extracted label list actually changed since the last call, so repeated polling is a cheap no-op.
 */
@Service
public class CandidateProjectService {

    /** Matches a `<project name="...">` opening tag, capturing the label; case-insensitive, tolerant of extra whitespace. */
    private static final Pattern PROJECT_TAG =
            Pattern.compile("<project\\s+name=\"([^\"]*)\"\\s*>", Pattern.CASE_INSENSITIVE);

    private final CandidateProjectManager candidateProjectManager;
    private final CvGenerationService cvGenerationService;

    public CandidateProjectService(CandidateProjectManager candidateProjectManager,
                                    CvGenerationService cvGenerationService) {
        this.candidateProjectManager = candidateProjectManager;
        this.cvGenerationService = cvGenerationService;
    }

    /** The current parsed project catalog. */
    public List<String> listProjects() {
        return candidateProjectManager.findAllLabels();
    }

    /**
     * Same catalog as {@link #listProjects()} but with each row's id, as {@code {"id":.., "label":..}}
     * maps — lets the frontend capture a best-effort {@code KnowledgeBankEntry.projectId} hint
     * alongside the label (see {@link com.jobsearcher.manager.CandidateProjectManager#findAllOrdered()}
     * for the staleness caveat).
     */
    public List<Map<String, Object>> listProjectsWithIds() {
        return candidateProjectManager.findAllOrdered().stream()
                .map(p -> Map.<String, Object>of("id", p.getId(), "label", p.getLabel()))
                .toList();
    }

    /**
     * Re-extracts the {@code <project name="...">} labels from the master CV and, only if the
     * ordered label list actually changed, replaces the DB catalog. Synchronous and cheap — no
     * queueing, no LLM call, safe to call on every request.
     */
    public void ensureParsed() {
        String masterCv = cvGenerationService.getMasterCv();
        if (masterCv.isBlank()) return;
        List<String> labels = extractLabels(masterCv);
        if (labels.equals(candidateProjectManager.findAllLabels())) return;
        candidateProjectManager.replaceAll(labels);
    }

    /** Extracts every distinct {@code <project name="...">} label, in the order it appears in the text. */
    private List<String> extractLabels(String masterCv) {
        Set<String> seen = new LinkedHashSet<>();
        Matcher m = PROJECT_TAG.matcher(masterCv);
        while (m.find()) {
            String label = m.group(1).trim();
            if (!label.isEmpty()) seen.add(label);
        }
        return new ArrayList<>(seen);
    }
}
