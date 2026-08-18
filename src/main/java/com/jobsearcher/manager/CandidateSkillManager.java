package com.jobsearcher.manager;

import com.jobsearcher.model.CandidateSkill;
import com.jobsearcher.repository.CandidateSkillRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** CRUD + dedup for the {@code /profile} "Skills" tab table backing {@link CandidateSkill}. */
@Component
public class CandidateSkillManager {

    public static final int PAGE_SIZE = 10;

    private final CandidateSkillRepository repository;

    public CandidateSkillManager(CandidateSkillRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Page<CandidateSkill> findPage(int page) {
        return repository.findAllByOrderByIdDesc(PageRequest.of(page, PAGE_SIZE));
    }

    /** Every skill name, insertion order — the candidate's side of vector-match/skill-gap scoring. */
    @Transactional(readOnly = true)
    public List<String> findAllSkillNames() {
        return repository.findAllByOrderByIdAsc().stream().map(CandidateSkill::getSkill).toList();
    }

    /**
     * Adds each of {@code skills} that isn't already present (case-insensitive, both against the
     * existing table and within the batch itself), trimmed and blank-filtered. Never replaces or
     * touches existing rows — see the "Import from Master CV" button, which is additive by design so
     * repeated imports don't clobber manually-curated rows.
     */
    @Transactional
    public int addAllDeduped(List<String> skills) {
        Set<String> seen = new LinkedHashSet<>();
        for (CandidateSkill existing : repository.findAll()) {
            if (existing.getSkill() != null) seen.add(existing.getSkill().toLowerCase(Locale.ROOT));
        }
        LocalDateTime now = LocalDateTime.now();
        int added = 0;
        for (String raw : skills) {
            if (raw == null) continue;
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) continue;
            String key = trimmed.toLowerCase(Locale.ROOT);
            if (!seen.add(key)) continue;
            repository.save(new CandidateSkill(trimmed, now));
            added++;
        }
        return added;
    }

    @Transactional
    public void deleteAll() {
        repository.deleteAllInBatch();
    }

    @Transactional
    public void delete(Long id) {
        repository.deleteById(id);
    }
}
