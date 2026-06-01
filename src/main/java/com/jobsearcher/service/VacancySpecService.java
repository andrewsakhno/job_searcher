package com.jobsearcher.service;

import com.jobsearcher.model.JobPosting;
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
                specs.add((root, query, cb) -> cb.or(
                        cb.isNull(root.get("applied")),
                        cb.isFalse(root.get("applied"))));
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
                    var skillsLower = cb.lower(cb.coalesce(root.<String>get("skills"), ""));
                    var wrapped = cb.concat(cb.literal(","), cb.concat(skillsLower, cb.literal(",")));
                    var noSpaceAfter = cb.function("replace", String.class,
                            wrapped, cb.literal(", "), cb.literal(","));
                    var normalized = cb.function("replace", String.class,
                            noSpaceAfter, cb.literal(" ,"), cb.literal(","));
                    List<Predicate> orPreds = new ArrayList<>();
                    for (String skill : includedSkills) {
                        orPreds.add(cb.like(normalized, "%," + skill.toLowerCase().trim() + ",%"));
                    }
                    return cb.or(orPreds.toArray(new Predicate[0]));
                });
            }

            for (String skill : excludedSkills) {
                final String excludeSkill = skill;
                specs.add((root, query, cb) -> {
                    var skillsLower = cb.lower(cb.coalesce(root.<String>get("skills"), ""));
                    var wrapped = cb.concat(cb.literal(","), cb.concat(skillsLower, cb.literal(",")));
                    var noSpaceAfter = cb.function("replace", String.class,
                            wrapped, cb.literal(", "), cb.literal(","));
                    var normalized = cb.function("replace", String.class,
                            noSpaceAfter, cb.literal(" ,"), cb.literal(","));
                    return cb.not(cb.like(normalized, "%," + excludeSkill.toLowerCase().trim() + ",%"));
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
                    var skillsLower = cb.lower(cb.coalesce(root.<String>get("skills"), ""));
                    var wrapped = cb.concat(cb.literal(","), cb.concat(skillsLower, cb.literal(",")));
                    var noSpaceAfter = cb.function("replace", String.class, wrapped, cb.literal(", "), cb.literal(","));
                    var normalized = cb.function("replace", String.class, noSpaceAfter, cb.literal(" ,"), cb.literal(","));
                    boostPreds.add(cb.like(normalized, "%," + s.toLowerCase() + ",%"));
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

            Predicate notApplied   = cb.or(cb.isNull(root.get("applied")),   cb.isFalse(root.get("applied")));
            Predicate notDismissed = cb.or(cb.isNull(root.get("dismissed")), cb.isFalse(root.get("dismissed")));
            Predicate anyPreferred = cb.or(boostPreds.toArray(new Predicate[0]));
            Predicate fresh = cb.greaterThanOrEqualTo(root.get("discoveredAt"), LocalDateTime.now().minusDays(2));
            Predicate active = cb.and(notApplied, notDismissed);
            Expression<Integer> boost = cb.<Integer>selectCase()
                    .when(cb.and(active, fresh), 0)                        // Block 0: all fresh active items
                    .when(cb.and(active, anyPreferred), 1)                 // Block 1: old active preferred items
                    .when(active, 2)                                       // Block 2: old active non-preferred items
                    .otherwise(3);                                          // Block 3: applied/dismissed items
            query.orderBy(cb.asc(boost), cb.desc(root.get("discoveredAt")));
            return null;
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
