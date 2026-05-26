package com.jobsearcher.service;

import com.jobsearcher.model.JobPosting;
import jakarta.persistence.criteria.Predicate;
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

    private static final List<String> FILTER_FIELDS = List.of("title", "company", "skills", "location");

    private final FilterConfigService filterConfigService;

    public VacancySpecService(FilterConfigService filterConfigService) {
        this.filterConfigService = filterConfigService;
    }

    public Specification<JobPosting> build(String keyword, boolean smartFilter) {
        return build(keyword, smartFilter, null, null, null, null, null);
    }

    public Specification<JobPosting> build(String keyword,
                                           boolean smartFilter,
                                           Collection<String> selectedLocations,
                                           Collection<String> selectedCompanies,
                                           Collection<String> selectedSkills,
                                           Collection<String> selectedSources,
                                           Collection<String> selectedActions) {
        List<Specification<JobPosting>> specs = new ArrayList<>();

        if (!smartFilter && keyword != null && !keyword.isBlank()) {
            String pattern = "%" + keyword.toLowerCase() + "%";
            specs.add((root, query, cb) -> cb.like(cb.lower(root.get("title")), pattern));
        }

        if (smartFilter) {
            String filterStr = (keyword != null && !keyword.isBlank())
                    ? keyword
                    : filterConfigService.getEffectiveFilter();
            List<String> tokens = FilterConfigService.parseValidTokens(filterStr);
            if (!tokens.isEmpty()) {
                List<String> included = tokens.stream()
                        .filter(t -> !t.startsWith("-"))
                        .map(String::toLowerCase)
                        .toList();

                List<String> excluded = tokens.stream()
                        .filter(t -> t.startsWith("-"))
                        .map(t -> t.substring(1).toLowerCase())
                        .filter(s -> !s.isBlank())
                        .toList();

                if (!included.isEmpty()) {
                    specs.add((root, query, cb) -> {
                        List<Predicate> predicates = new ArrayList<>();
                        for (String term : included) {
                            String likePattern = "%" + term + "%";
                            for (String field : FILTER_FIELDS) {
                                predicates.add(cb.like(
                                        cb.lower(cb.coalesce(root.<String>get(field), "")),
                                        likePattern));
                            }
                        }
                        return cb.or(predicates.toArray(new Predicate[0]));
                    });
                }

                for (String term : excluded) {
                    final String likePattern = "%" + term + "%";
                    specs.add((root, query, cb) -> {
                        List<Predicate> exPredicates = new ArrayList<>();
                        for (String field : FILTER_FIELDS) {
                            exPredicates.add(cb.like(
                                    cb.lower(cb.coalesce(root.<String>get(field), "")),
                                    likePattern));
                        }
                        return cb.not(cb.or(exPredicates.toArray(new Predicate[0])));
                    });
                }
            }
        }

        if (selectedLocations != null && !selectedLocations.isEmpty()) {
            specs.add((root, query, cb) -> root.get("location").in(selectedLocations));
        }

        if (selectedCompanies != null && !selectedCompanies.isEmpty()) {
            specs.add((root, query, cb) -> root.get("company").in(selectedCompanies));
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

        return specs.stream().reduce(Specification.where(null), Specification::and);
    }

    public Specification<JobPosting> buildWithSince(String keyword, boolean smartFilter, long sinceEpochMs) {
        return buildWithSince(keyword, smartFilter, sinceEpochMs, null, null, null, null, null);
    }

    public Specification<JobPosting> buildWithSince(String keyword,
                                                    boolean smartFilter,
                                                    long sinceEpochMs,
                                                    Collection<String> selectedLocations,
                                                    Collection<String> selectedCompanies,
                                                    Collection<String> selectedSkills,
                                                    Collection<String> selectedSources,
                                                    Collection<String> selectedActions) {
        LocalDateTime since = LocalDateTime.ofInstant(Instant.ofEpochMilli(sinceEpochMs), ZoneId.systemDefault());
        return build(keyword, smartFilter, selectedLocations, selectedCompanies, selectedSkills, selectedSources, selectedActions)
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
