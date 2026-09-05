package com.jobsearcher.service;

import com.jobsearcher.model.Skill;
import com.jobsearcher.repository.SkillRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves scraped skill/role text onto the existing spelling in the DB (case- and edge-whitespace-
 * insensitive), so scrapers writing the same skill with different casing (e.g. "JavaScript" vs
 * "javascript") converge onto one entry instead of drifting into duplicates.
 *
 * <p>Skills resolve onto persisted {@link Skill} rows (the {@code skills} table is the standing
 * vocabulary, referenced many-to-one by every vacancy that lists it — see {@link
 * com.jobsearcher.model.JobPosting#getSkillEntities()}). Roles stay plain per-job text (there is no
 * roles vocabulary table), so they're still canonicalized as CSV strings.
 */
@Service
public class SkillCanonicalizationService {

    private final JdbcTemplate jdbc;
    private final SkillRepository skillRepository;

    public SkillCanonicalizationService(JdbcTemplate jdbc, SkillRepository skillRepository) {
        this.jdbc = jdbc;
        this.skillRepository = skillRepository;
    }

    /** Snapshot of every persisted {@link Skill}, keyed by normalized (lower + trim) name — load once per batch. */
    public Map<String, Skill> loadSkillCache() {
        Map<String, Skill> cache = new HashMap<>();
        for (Skill s : skillRepository.findAll()) {
            cache.putIfAbsent(s.getName().trim().toLowerCase(), s);
        }
        return cache;
    }

    /**
     * Resolves each comma-separated token to a persisted {@link Skill}, from {@code cache} (a map
     * previously loaded by {@link #loadSkillCache()}). A name with no existing match is inserted
     * immediately and registered in {@code cache}, so several jobs in the same batch introducing the
     * same never-seen-before skill converge on one DB row instead of racing duplicate inserts against
     * the {@code skills.name} unique constraint. Duplicate names within the same CSV collapse to one
     * entry.
     *
     * <p>{@code cache} only dedupes within one caller's batch: the scheduled search cycle and a
     * manually triggered one each load their own snapshot and can still race each other inserting the
     * same brand-new name. On that race the losing insert's {@link DataIntegrityViolationException} is
     * swallowed and the row re-fetched by name, instead of propagating out and failing the whole
     * caller's batch (was causing manual "Search Vacancies" to 500 after several minutes of work).
     */
    public List<Skill> resolveSkills(String csv, Map<String, Skill> cache) {
        if (csv == null || csv.isBlank()) return List.of();
        List<Skill> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (String raw : csv.split(",")) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            String key = t.toLowerCase();
            Skill skill = cache.get(key);
            if (skill == null) {
                skill = insertOrFetch(t);
                cache.put(key, skill);
            }
            if (seen.add(skill.getId())) out.add(skill);
        }
        return out;
    }

    private Skill insertOrFetch(String name) {
        try {
            return skillRepository.save(new Skill(name));
        } catch (DataIntegrityViolationException e) {
            return skillRepository.findByNameIgnoreCase(name)
                    .orElseThrow(() -> e);
        }
    }

    /**
     * Tokenizes each raw term (e.g. an SEO-style category slug like {@code "Senior-Golang-Architect"})
     * and matches word n-grams (up to 3 words, to catch multi-word skill names) against {@code cache}'s
     * keys, so hyphenated/compound source text yields the real atomic skill names it contains ({@code
     * "Golang"}) instead of being stored verbatim as one bogus multi-word "skill". Rows flagged {@link
     * Skill#isNotSkill()} are skipped. Meant for sources whose only skill signal is free-form/slug text
     * rather than an already-clean technology list (see {@link
     * com.jobsearcher.scraper.HimalayasScraperService}).
     */
    public List<String> matchKnownSkills(Collection<String> rawTerms, Map<String, Skill> cache) {
        if (rawTerms == null || rawTerms.isEmpty()) return List.of();
        Set<String> matched = new LinkedHashSet<>();
        for (String raw : rawTerms) {
            if (raw == null || raw.isBlank()) continue;
            String[] tokens = raw.toLowerCase().trim().split("[^a-z0-9]+");
            for (int i = 0; i < tokens.length; i++) {
                if (tokens[i].isEmpty()) continue;
                StringBuilder ngram = new StringBuilder(tokens[i]);
                for (int len = 1; len <= 3 && i + len <= tokens.length; len++) {
                    if (len > 1) ngram.append(' ').append(tokens[i + len - 1]);
                    Skill skill = cache.get(ngram.toString());
                    if (skill != null && !skill.isNotSkill()) matched.add(skill.getName());
                }
            }
        }
        return new ArrayList<>(matched);
    }

    /** Snapshot of the current canonical spelling per normalized (lower + trim) role — load once per drain batch. */
    public Map<String, String> loadCanonicalRoles() {
        Map<String, String> canonical = new HashMap<>();
        jdbc.query("SELECT DISTINCT role FROM vacancy_roles", rs -> {
            String v = rs.getString(1);
            if (v == null || v.isBlank()) return;
            canonical.putIfAbsent(v.trim().toLowerCase(), v.trim());
        });
        return canonical;
    }

    /**
     * Rewrites each comma-separated role token to its canonical spelling from {@code canonical} (a
     * map previously loaded by {@link #loadCanonicalRoles()}). A token with no existing match
     * registers itself as the canonical spelling for the rest of the batch.
     */
    public String canonicalize(String csv, Map<String, String> canonical) {
        if (csv == null || csv.isBlank()) return csv;
        List<String> out = new ArrayList<>();
        for (String raw : csv.split(",")) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            String existing = canonical.putIfAbsent(t.toLowerCase(), t);
            out.add(existing != null ? existing : t);
        }
        return out.isEmpty() ? null : String.join(",", out);
    }
}
