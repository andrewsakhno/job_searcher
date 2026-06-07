package com.jobsearcher.service;

import com.jobsearcher.config.VacanciesSortConfig;
import com.jobsearcher.model.JobPosting;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.ListJoin;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

@Service
public class VacancySpecService {

    private static final Logger log = LoggerFactory.getLogger(VacancySpecService.class);

    private final VacanciesSortConfig sortConfig;

    public VacancySpecService() {
        this(new VacanciesSortConfig());
    }

    @Autowired
    public VacancySpecService(VacanciesSortConfig sortConfig) {
        this.sortConfig = sortConfig;
    }

    public Specification<JobPosting> build(String keyword) {
        return build(keyword, null, null, null, null, null, null);
    }

    public Specification<JobPosting> build(String keyword,
                                           Collection<String> selectedLocations,
                                           Collection<String> selectedCompanies,
                                           Collection<String> selectedTitleFilters,
                                           Collection<String> selectedSkills,
                                           Collection<String> selectedSources,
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
            for (String t : excludedTitles) {
                final String pat = "%" + t.toLowerCase() + "%";
                specs.add((root, query, cb) ->
                        cb.not(cb.like(cb.lower(cb.coalesce(root.<String>get("title"), "")), pat)));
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
                specs.add((root, query, cb) -> {
                    List<Predicate> orPreds = new ArrayList<>();
                    for (String skill : includedSkills) {
                        Subquery<String> sq = query.subquery(String.class);
                        var subRoot = sq.correlate(root);
                        ListJoin<JobPosting, String> skillJoin = subRoot.joinList("skillList");
                        sq.select(skillJoin).where(cb.equal(cb.lower(skillJoin), skill.toLowerCase()));
                        orPreds.add(cb.exists(sq));
                    }
                    return cb.or(orPreds.toArray(new Predicate[0]));
                });
            }

            for (String skill : excludedSkills) {
                specs.add((root, query, cb) -> {
                    Subquery<String> sq = query.subquery(String.class);
                    var subRoot = sq.correlate(root);
                    ListJoin<JobPosting, String> skillJoin = subRoot.joinList("skillList");
                    sq.select(skillJoin).where(cb.equal(cb.lower(skillJoin), skill.toLowerCase()));
                    return cb.not(cb.exists(sq));
                });
            }
        }

        log.debug("Built spec: keyword={}, locations={}, companies={}, titles={}, skills={}, sources={}, actions={}",
                keyword,
                size(selectedLocations), size(selectedCompanies),
                size(selectedTitleFilters), size(selectedSkills),
                size(selectedSources), size(selectedActions));

        return specs.stream().reduce(Specification.where(null), Specification::and);
    }

    private static int size(Collection<?> c) {
        return c == null ? 0 : c.size();
    }

    // Returns a Specification that adds a single ORDER BY:
    //   CASE WHEN <any preferred condition matches> THEN 0 ELSE 1 END ASC, discovered_at DESC
    // All four filter types are folded into one CASE WHEN so only one orderBy() call is made.
    // Skips the orderBy on count queries to avoid affecting pagination COUNT(*).
    public Specification<JobPosting> buildPreferredBoost(
            List<String> preferredSkills,
            List<String> preferredTitles,
            List<String> preferredCompanies,
            List<String> preferredLocations) {

        boolean hasAny = (preferredSkills != null && !preferredSkills.isEmpty())
                || (preferredTitles != null && !preferredTitles.isEmpty())
                || (preferredCompanies != null && !preferredCompanies.isEmpty())
                || (preferredLocations != null && !preferredLocations.isEmpty());
        if (!hasAny) return Specification.where(null);

        return (root, query, cb) -> {
            if (Long.class.equals(query.getResultType())) return null;

            List<Predicate> boostPreds = new ArrayList<>();

            if (preferredSkills != null) {
                preferredSkills.forEach(s -> {
                    Subquery<String> sq = query.subquery(String.class);
                    var subRoot = sq.correlate(root);
                    ListJoin<JobPosting, String> skillJoin = subRoot.joinList("skillList");
                    sq.select(skillJoin).where(cb.equal(cb.lower(skillJoin), s.toLowerCase()));
                    boostPreds.add(cb.exists(sq));
                });
            }
            if (preferredTitles != null) {
                preferredTitles.forEach(t -> boostPreds.add(cb.like(
                        cb.lower(cb.coalesce(root.<String>get("title"), "")),
                        "%" + t.toLowerCase() + "%")));
            }
            if (preferredCompanies != null) {
                preferredCompanies.forEach(c -> boostPreds.add(cb.equal(root.get("company"), c)));
            }
            if (preferredLocations != null) {
                preferredLocations.forEach(l -> {
                    Subquery<String> locSubquery = query.subquery(String.class);
                    var subRoot = locSubquery.correlate(root);
                    ListJoin<JobPosting, String> locJoin = subRoot.joinList("locations");
                    locSubquery.select(locJoin).where(cb.equal(locJoin, l));
                    boostPreds.add(cb.exists(locSubquery));
                });
            }

            Predicate notApplied = cb.isNull(root.get("appliedAt"));
            Predicate notDismissed = cb.or(cb.isNull(root.get("dismissed")), cb.isFalse(root.get("dismissed")));
            Predicate anyPreferred = cb.or(boostPreds.toArray(new Predicate[0]));
            Predicate fresh = cb.greaterThanOrEqualTo(root.get("discoveredAt"),
                    LocalDateTime.now().minusDays(sortConfig.getFreshAgeDays()));
            Predicate active = cb.and(notApplied, notDismissed);

            List<VacanciesSortConfig.SortBlock> blocks = sortConfig.getBlocks();
            var caseExpr = cb.<Integer>selectCase();
            for (int i = 0; i < blocks.size() - 1; i++) {
                List<String> require = blocks.get(i).getRequire();
                if (require == null || require.isEmpty()) continue;
                Predicate cond = buildBlockCondition(require, active, fresh, anyPreferred, cb);
                caseExpr.when(cond, i);
            }
            Expression<Integer> boost = caseExpr.otherwise(blocks.size() - 1);

            query.orderBy(cb.asc(boost), cb.desc(root.get("discoveredAt")));
            return null;
        };
    }

    private Predicate buildBlockCondition(List<String> require, Predicate active, Predicate fresh,
                                          Predicate anyPreferred, jakarta.persistence.criteria.CriteriaBuilder cb) {
        List<Predicate> preds = new ArrayList<>();
        for (String cond : require) {
            switch (cond) {
                case "active"    -> preds.add(active);
                case "fresh"     -> preds.add(fresh);
                case "preferred" -> preds.add(anyPreferred);
                default          -> log.warn("Unknown sort condition '{}' in vacancies-sort.yml, ignored", cond);
            }
        }
        return preds.isEmpty() ? cb.conjunction() : cb.and(preds.toArray(new Predicate[0]));
    }

    public Specification<JobPosting> buildExcludedOlderThan(
            LocalDateTime cutoff,
            List<String> excludedCompanies,
            List<String> excludedLocations,
            List<String> excludedTitles,
            List<String> excludedSkills) {

        return (root, query, cb) -> {
            List<Predicate> orPreds = new ArrayList<>();

            if (!excludedCompanies.isEmpty()) {
                orPreds.add(root.get("company").in(excludedCompanies));
            }

            if (!excludedLocations.isEmpty()) {
                // Excluded if job has ≥1 location AND every location is in the excluded set
                Subquery<String> anyLocSq = query.subquery(String.class);
                var subRoot1 = anyLocSq.correlate(root);
                ListJoin<JobPosting, String> locJoin1 = subRoot1.joinList("locations");
                anyLocSq.select(locJoin1);

                Subquery<String> nonExcSq = query.subquery(String.class);
                var subRoot2 = nonExcSq.correlate(root);
                ListJoin<JobPosting, String> locJoin2 = subRoot2.joinList("locations");
                nonExcSq.select(locJoin2).where(cb.not(locJoin2.in(excludedLocations)));

                orPreds.add(cb.and(cb.exists(anyLocSq), cb.not(cb.exists(nonExcSq))));
            }

            for (String title : excludedTitles) {
                orPreds.add(cb.like(
                    cb.lower(cb.coalesce(root.<String>get("title"), "")),
                    "%" + title.toLowerCase() + "%"));
            }

            for (String skill : excludedSkills) {
                Subquery<String> sq = query.subquery(String.class);
                var subRoot = sq.correlate(root);
                ListJoin<JobPosting, String> skillJoin = subRoot.joinList("skillList");
                sq.select(skillJoin).where(cb.equal(cb.lower(skillJoin), skill.toLowerCase()));
                orPreds.add(cb.exists(sq));
            }

            if (orPreds.isEmpty()) return cb.disjunction(); // no exclude filters → delete nothing

            return cb.and(
                cb.lessThan(root.get("discoveredAt"), cutoff),
                cb.or(orPreds.toArray(new Predicate[0]))
            );
        };
    }

    public Specification<JobPosting> buildWithSince(String keyword, long sinceEpochMs) {
        return buildWithSince(keyword, sinceEpochMs, null, null, null, null, null, null);
    }

    public Specification<JobPosting> buildWithSince(String keyword,
                                                    long sinceEpochMs,
                                                    Collection<String> selectedLocations,
                                                    Collection<String> selectedCompanies,
                                                    Collection<String> selectedTitleFilters,
                                                    Collection<String> selectedSkills,
                                                    Collection<String> selectedSources,
                                                    Collection<String> selectedActions) {
        LocalDateTime since = LocalDateTime.ofInstant(Instant.ofEpochMilli(sinceEpochMs), ZoneId.systemDefault());
        return build(keyword, selectedLocations, selectedCompanies, selectedTitleFilters, selectedSkills, selectedSources, selectedActions)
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
