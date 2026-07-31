package com.jobsearcher.manager;

import com.jobsearcher.model.CandidateProject;
import com.jobsearcher.repository.CandidateProjectRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Component
public class CandidateProjectManager {

    private final CandidateProjectRepository repository;

    public CandidateProjectManager(CandidateProjectRepository repository) {
        this.repository = repository;
    }

    /** The parsed project labels, in the order the LLM found them in the master CV. */
    @Transactional(readOnly = true)
    public List<String> findAllLabels() {
        return repository.findAllByOrderByIdAsc().stream().map(CandidateProject::getLabel).toList();
    }

    /**
     * The parsed catalog with ids — lets the frontend capture {@code CandidateProject.id} as a
     * best-effort {@code KnowledgeBankEntry.projectId} hint alongside the free-text label. Note ids
     * are NOT stable: {@link #replaceAll} wholesale-replaces every row on each re-parse, so a
     * captured id can go stale the next time the master CV changes — never join against it.
     */
    @Transactional(readOnly = true)
    public List<CandidateProject> findAllOrdered() {
        return repository.findAllByOrderByIdAsc();
    }

    /**
     * Replaces the whole catalog with {@code labels} — this table is a derived cache of the master
     * CV, so a fresh parse always fully supersedes the previous one rather than merging.
     */
    @Transactional
    public void replaceAll(List<String> labels) {
        repository.deleteAllInBatch();
        LocalDateTime now = LocalDateTime.now();
        for (String label : labels) {
            repository.save(new CandidateProject(label, now));
        }
    }
}
