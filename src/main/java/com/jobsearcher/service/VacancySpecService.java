package com.jobsearcher.service;

import com.jobsearcher.config.VacanciesSortConfig;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.Skill;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.ListJoin;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class VacancySpecService {

    private static final Logger log = LoggerFactory.getLogger(VacancySpecService.class);

    private final VacanciesSortConfig sortConfig;
    private final JdbcTemplate jdbcTemplate;

    public VacancySpecService() {
        this(new VacanciesSortConfig(), null);
    }

    @Autowired
    public VacancySpecService(VacanciesSortConfig sortConfig, JdbcTemplate jdbcTemplate) {
        this.sortConfig = sortConfig;
        this.jdbcTemplate = jdbcTemplate;
    }

    public Specification<JobPosting> build(String keyword) {
        return build(keyword, null, null, null, null, null, null, null);
    }

    /**
     * Independent of the {@code selectedActions} filter (which is opt-in per-column and defaults to
     * showing everything) — this is a standalone AND-only predicate for the "Hide applied & deleted"
     * toggle, which must never be loosened by the Actions column filter's own selection.
     */
    public Specification<JobPosting> hideAppliedAndDismissed() {
        return (root, query, cb) -> cb.and(
                cb.isNull(root.get("appliedAt")),
                cb.or(cb.isNull(root.get("dismissed")), cb.isFalse(root.get("dismissed"))));
    }

    public Specification<JobPosting> build(String keyword,
                                           Collection<String> selectedLocations,
                                           Collection<String> selectedCompanies,
                                           Collection<String> selectedTitleFilters,
                                           Collection<String> selectedSkills,
                                           Collection<String> selectedSources,
                                           Collection<String> selectedSubSources,
                                           Collection<String> selectedActions) {
        List<Specification<JobPosting>> specs = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            String pattern = "%" + keyword.toLowerCase() + "%";
            specs.add((root, query, cb) -> cb.like(cb.lower(root.get("title")), pattern));
        }

        if (selectedLocations != null && !selectedLocations.isEmpty()) {
            specs.add((root, query, cb) -> {
                // Show job if: it has no locations, OR at least one location is NOT in the excluded set
                Subquery<String> anyLocSubquery = query.subquery(String.class);
                var subRoot = anyLocSubquery.correlate(root);
                ListJoin<JobPosting, String> locJoin = subRoot.joinList("locations");
                anyLocSubquery.select(locJoin);

                Subquery<String> nonExcludedSubquery = query.subquery(String.class);
                var subRoot2 = nonExcludedSubquery.correlate(root);
                ListJoin<JobPosting, String> locJoin2 = subRoot2.joinList("locations");
                nonExcludedSubquery.select(locJoin2).where(cb.not(locJoin2.in(selectedLocations)));

                return cb.or(cb.not(cb.exists(anyLocSubquery)), cb.exists(nonExcludedSubquery));
            });
        }

        if (selectedCompanies != null && !selectedCompanies.isEmpty()) {
            specs.add((root, query, cb) -> cb.not(root.get("company").in(selectedCompanies)));
        }

        if (selectedSources != null && !selectedSources.isEmpty()) {
            specs.add((root, query, cb) -> root.get("source").in(selectedSources));
        }

        if (selectedSubSources != null && !selectedSubSources.isEmpty()) {
            // subSource is null for every non-FreeHire row; NOT (NULL IN (...)) is NULL in SQL
            // (excluded by WHERE), so without the isNull() escape hatch every other row would
            // vanish the moment a single subSource exclusion is active.
            specs.add((root, query, cb) -> cb.or(
                    cb.isNull(root.get("subSource")),
                    cb.not(root.get("subSource").in(selectedSubSources))));
        }

        if (selectedActions != null) {
            boolean showApplied   = selectedActions.contains("apply");
            boolean showDismissed = selectedActions.contains("delete");
            if (!showApplied) {
                specs.add((root, query, cb) -> cb.isNull(root.get("appliedAt")));
            }
            if (!showDismissed) {
                specs.add((root, query, cb) -> cb.or(
                        cb.isNull(root.get("dismissed")),
                        cb.isFalse(root.get("dismissed"))));
            }
        }

        if (selectedTitleFilters != null && !selectedTitleFilters.isEmpty()) {
            List<String> includedTitles = new ArrayList<>();
            List<String> excludedTitles = new ArrayList<>();
            for (String t : selectedTitleFilters) {
                if (t.startsWith("-")) {
                    excludedTitles.add(t.substring(1).trim());
                } else {
                    includedTitles.add(t.trim());
                }
            }
            if (!includedTitles.isEmpty()) {
                specs.add((root, query, cb) -> {
                    List<Predicate> orPreds = new ArrayList<>();
                    for (String t : includedTitles) {
                        orPreds.add(cb.like(cb.lower(cb.coalesce(root.<String>get("title"), "")),
                                "%" + t.toLowerCase() + "%"));
                    }
                    return cb.or(orPreds.toArray(new Predicate[0]));
                });
            }
            if (!excludedTitles.isEmpty()) {
                // A separate NOT LIKE predicate per excluded title (ANDed together) forces Postgres to
                // run every pattern against every row — with hundreds of accumulated exclusions (this
                // filter grows unbounded with usage) that's several seconds of wall time. Matching in
                // Postgres via a single combined regex doesn't help either: passed as a JDBC parameter
                // it's *slower* than the original N predicates (measured 20s+, apparently because
                // pgjdbc's extended query protocol defeats Postgres's per-execution compiled-regex
                // reuse), and embedding it as SQL literal text made no difference since pgjdbc uses the
                // extended protocol regardless. Doing the substring match in Java — after pulling just
                // (id, title) — sidesteps the whole problem.
                Set<Long> nonExcludedIds = resolveNonExcludedTitleIds(excludedTitles);
                specs.add((root, query, cb) -> root.get("id").in(nonExcludedIds));
            }
        }

        if (selectedSkills != null && !selectedSkills.isEmpty()) {
            List<String> includedSkills = new ArrayList<>();
            List<String> excludedSkills = new ArrayList<>();

            for (String skill : selectedSkills) {
                if (skill.startsWith("-")) {
                    excludedSkills.add(skill.substring(1).trim());
                } else {
                    includedSkills.add(skill.trim());
                }
            }

            if (!includedSkills.isEmpty()) {
                List<String> lowered = includedSkills.stream().map(String::toLowerCase).toList();
                specs.add((root, query, cb) -> existsSkillOrRoleIn(root, query, cb, lowered));
            }

            if (!excludedSkills.isEmpty()) {
                List<String> lowered = excludedSkills.stream().map(String::toLowerCase).toList();
                specs.add((root, query, cb) -> cb.not(existsSkillOrRoleIn(root, query, cb, lowered)));
            }
        }

        log.debug("Built spec: keyword={}, locations={}, companies={}, titles={}, skills={}, sources={}, subSources={}, actions={}",
                keyword,
                size(selectedLocations), size(selectedCompanies),
                size(selectedTitleFilters), size(selectedSkills),
                size(selectedSources), size(selectedSubSources), size(selectedActions));

        return specs.stream().reduce(Specification.where(null), Specification::and);
    }

    private static int size(Collection<?> c) {
        return c == null ? 0 : c.size();
    }

    // Matches excluded titles in Java rather than Postgres (see the comment at the call site).
    // A plain per-pattern String.contains() loop beat a single compiled alternation Pattern here —
    // Java's backtracking regex engine retries every alternative at every position, while indexOf
    // is a tuned intrinsic; both are O(patterns x rows) but the constant factor differs a lot at
    // ~900 patterns x 15k rows.
    private Set<Long> resolveNonExcludedTitleIds(List<String> excludedTitles) {
        List<String> lowered = excludedTitles.stream().map(String::toLowerCase).toList();
        Set<Long> result = new HashSet<>();
        jdbcTemplate.query("SELECT id, title FROM job_postings", rs -> {
            String title = rs.getString("title");
            String lower = title == null ? "" : title.toLowerCase();
            for (String t : lowered) {
                if (lower.contains(t)) {
                    return;
                }
            }
            result.add(rs.getLong("id"));
        });
        return result;
    }

    // A single EXISTS(... value IN (:values)) correlated subquery on the given @ElementCollection
    // field, shared so that N filtered values cost one subquery instead of N separately-OR'd
    // EXISTS clauses.
    private static Subquery<String> existsInCollection(Root<JobPosting> root, CriteriaQuery<?> query,
                                                        CriteriaBuilder cb, String collectionField,
                                                        Collection<String> lowerCaseValues) {
        Subquery<String> sq = query.subquery(String.class);
        var subRoot = sq.correlate(root);
        ListJoin<JobPosting, String> join = subRoot.joinList(collectionField);
        sq.select(join).where(cb.lower(join).in(lowerCaseValues));
        return sq;
    }

    /**
     * The "skills" filter is user-facing and also covers {@code roleList} (source-side job
     * categories like InHire's "non_it_sales", surfaced to the UI as skill-shaped badges) — so
     * a value typed/clicked as a "skill" filter matches either collection. {@code skills} is now a
     * many-to-one join to {@link Skill}, so it needs its own subquery (join on the entity, filter on
     * its {@code name}) rather than the plain-string {@link #existsInCollection}.
     */
    private static Predicate existsSkillOrRoleIn(Root<JobPosting> root, CriteriaQuery<?> query,
                                                  CriteriaBuilder cb, Collection<String> lowerCaseValues) {
        return cb.or(
                cb.exists(existsSkillEntityIn(root, query, cb, lowerCaseValues)),
                cb.exists(existsInCollection(root, query, cb, "roleList", lowerCaseValues)));
    }

    private static Subquery<Long> existsSkillEntityIn(Root<JobPosting> root, CriteriaQuery<?> query,
                                                       CriteriaBuilder cb, Collection<String> lowerCaseValues) {
        Subquery<Long> sq = query.subquery(Long.class);
        var subRoot = sq.correlate(root);
        ListJoin<JobPosting, Skill> join = subRoot.joinList("skills");
        sq.select(join.get("id")).where(cb.lower(join.get("name")).in(lowerCaseValues));
        return sq;
    }

    private static Subquery<String> existsLocationIn(Root<JobPosting> root, CriteriaQuery<?> query,
                                                      CriteriaBuilder cb, Collection<String> values) {
        Subquery<String> sq = query.subquery(String.class);
        var subRoot = sq.correlate(root);
        ListJoin<JobPosting, String> locJoin = subRoot.joinList("locations");
        sq.select(locJoin).where(locJoin.in(values));
        return sq;
    }

    // Returns a Specification that adds a single ORDER BY:
    //   CASE WHEN <any preferred condition matches> THEN 0 ELSE 1 END ASC, discovered_at DESC
    // All four filter types are folded into one CASE WHEN so only one orderBy() call is made.
    // Skips the orderBy on count queries to avoid affecting pagination COUNT(*).
    public Specification<JobPosting> buildPreferredBoost(
            List<String> preferredSkills,
            List<String> preferredTitles,
            List<String> preferredCompanies,
            List<String> preferredLocations,
            List<String> preferredSubSources,
            boolean anyMarked) {

        boolean hasAny = (preferredSkills != null && !preferredSkills.isEmpty())
                || (preferredTitles != null && !preferredTitles.isEmpty())
                || (preferredCompanies != null && !preferredCompanies.isEmpty())
                || (preferredLocations != null && !preferredLocations.isEmpty())
                || (preferredSubSources != null && !preferredSubSources.isEmpty());
        if (!hasAny && !anyMarked) return Specification.where(null);

        return (root, query, cb) -> {
            if (Long.class.equals(query.getResultType())) return null;

            List<Predicate> boostPreds = new ArrayList<>();

            if (preferredSkills != null && !preferredSkills.isEmpty()) {
                List<String> lowered = preferredSkills.stream().map(String::toLowerCase).toList();
                boostPreds.add(existsSkillOrRoleIn(root, query, cb, lowered));
            }
            if (preferredTitles != null) {
                preferredTitles.forEach(t -> boostPreds.add(cb.like(
                        cb.lower(cb.coalesce(root.<String>get("title"), "")),
                        "%" + t.toLowerCase() + "%")));
            }
            if (preferredCompanies != null && !preferredCompanies.isEmpty()) {
                boostPreds.add(root.get("company").in(preferredCompanies));
            }
            if (preferredLocations != null && !preferredLocations.isEmpty()) {
                boostPreds.add(cb.exists(existsLocationIn(root, query, cb, preferredLocations)));
            }
            if (preferredSubSources != null && !preferredSubSources.isEmpty()) {
                boostPreds.add(root.get("subSource").in(preferredSubSources));
            }

            Predicate notApplied = cb.isNull(root.get("appliedAt"));
            Predicate notDismissed = cb.or(cb.isNull(root.get("dismissed")), cb.isFalse(root.get("dismissed")));
            Predicate anyPreferred = cb.or(boostPreds.toArray(new Predicate[0]));
            Predicate fresh = cb.greaterThanOrEqualTo(root.get("discoveredAt"),
                    LocalDateTime.now().minusDays(sortConfig.getFreshAgeDays()));
            Predicate active = cb.and(notApplied, notDismissed);
            Predicate marked = cb.isTrue(root.get("marked"));

            List<VacanciesSortConfig.SortBlock> blocks = sortConfig.getBlocks();
            var caseExpr = cb.<Integer>selectCase();
            for (int i = 0; i < blocks.size() - 1; i++) {
                List<String> require = blocks.get(i).getRequire();
                if (require == null || require.isEmpty()) continue;
                Predicate cond = buildBlockCondition(require, active, fresh, anyPreferred, marked, cb);
                caseExpr.when(cond, i);
            }
            Expression<Integer> boost = caseExpr.otherwise(blocks.size() - 1);

            query.orderBy(cb.asc(boost), cb.desc(root.get("discoveredAt")));
            return null;
        };
    }

    private Predicate buildBlockCondition(List<String> require, Predicate active, Predicate fresh,
                                          Predicate anyPreferred, Predicate marked,
                                          jakarta.persistence.criteria.CriteriaBuilder cb) {
        List<Predicate> preds = new ArrayList<>();
        for (String cond : require) {
            switch (cond) {
                case "active"    -> preds.add(active);
                case "fresh"     -> preds.add(fresh);
                case "preferred" -> preds.add(anyPreferred);
                case "marked"    -> preds.add(marked);
                default          -> log.warn("Unknown sort condition '{}' in vacancies-sort.yml, ignored", cond);
            }
        }
        return preds.isEmpty() ? cb.conjunction() : cb.and(preds.toArray(new Predicate[0]));
    }

    public Specification<JobPosting> buildWithSince(String keyword, long sinceEpochMs) {
        return buildWithSince(keyword, sinceEpochMs, null, null, null, null, null, null, null);
    }

    public Specification<JobPosting> buildWithSince(String keyword,
                                                    long sinceEpochMs,
                                                    Collection<String> selectedLocations,
                                                    Collection<String> selectedCompanies,
                                                    Collection<String> selectedTitleFilters,
                                                    Collection<String> selectedSkills,
                                                    Collection<String> selectedSources,
                                                    Collection<String> selectedSubSources,
                                                    Collection<String> selectedActions) {
        LocalDateTime since = LocalDateTime.ofInstant(Instant.ofEpochMilli(sinceEpochMs), ZoneId.systemDefault());
        return build(keyword, selectedLocations, selectedCompanies, selectedTitleFilters, selectedSkills, selectedSources, selectedSubSources, selectedActions)
                .and((root, query, cb) -> cb.greaterThanOrEqualTo(root.get("discoveredAt"), since));
    }

    /**
     * Resolve the raw {@code actions} URL param into the effective selection used by the spec.
     * <ul>
     *   <li>{@code null} or empty list (no URL param) → default: both {@code apply} and {@code delete} selected (all rows visible).</li>
     *   <li>List containing the literal {@code "none"} sentinel → empty selection (hide both applied and dismissed; only "active" rows remain).</li>
     *   <li>Otherwise → the listed values verbatim (filtered to known keys).</li>
     * </ul>
     */
    public static List<String> resolveActions(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of("apply", "delete");
        if (raw.size() == 1 && "none".equals(raw.iterator().next())) return List.of();
        return raw.stream()
                .filter(a -> "apply".equals(a) || "delete".equals(a))
                .distinct()
                .toList();
    }
}
