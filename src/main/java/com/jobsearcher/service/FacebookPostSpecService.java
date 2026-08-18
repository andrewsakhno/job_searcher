package com.jobsearcher.service;

import com.jobsearcher.model.FacebookPost;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Builds {@link Specification}s for the {@code /fbgroups} page's Group/Author column filters —
 * scoped-down sibling of {@link VacancySpecService}: excluded values are filtered out entirely,
 * preferred values stay visible and get sort-boosted to the top via {@link #buildPreferredBoost}.
 */
@Service
public class FacebookPostSpecService {

    public Specification<FacebookPost> build(int hours,
                                              Collection<String> excludedGroups,
                                              Collection<String> excludedAuthors,
                                              boolean showDeleted,
                                              boolean relevanceFilterEnabled,
                                              int relevanceFilterMinScore) {
        List<Specification<FacebookPost>> specs = new ArrayList<>();

        specs.add((root, query, cb) ->
                cb.greaterThan(root.get("scrapedAt"), LocalDateTime.now().minusHours(hours)));

        if (!showDeleted) {
            specs.add((root, query, cb) -> cb.isFalse(root.get("deleted")));
        }

        if (excludedGroups != null && !excludedGroups.isEmpty()) {
            specs.add((root, query, cb) -> cb.or(
                    cb.isNull(root.get("groupName")),
                    cb.not(root.get("groupName").in(excludedGroups))));
        }

        if (excludedAuthors != null && !excludedAuthors.isEmpty()) {
            specs.add((root, query, cb) -> cb.or(
                    cb.isNull(root.get("author")),
                    cb.not(root.get("author").in(excludedAuthors))));
        }

        // Posts not yet relevance-scored (null) stay visible — same "unknown passes through" idiom as
        // excludedGroups/excludedAuthors above — only a post scored below the threshold is hidden.
        if (relevanceFilterEnabled) {
            specs.add((root, query, cb) -> cb.or(
                    cb.isNull(root.get("relevanceScore")),
                    cb.greaterThanOrEqualTo(root.get("relevanceScore"), relevanceFilterMinScore)));
        }

        return specs.stream().reduce(Specification.where(null), Specification::and);
    }

    /** Sort boost only — skipped on count queries, same trick as {@link VacancySpecService#buildPreferredBoost}. */
    public Specification<FacebookPost> buildPreferredBoost(List<String> preferredGroups, List<String> preferredAuthors) {
        boolean hasAny = (preferredGroups != null && !preferredGroups.isEmpty())
                || (preferredAuthors != null && !preferredAuthors.isEmpty());
        if (!hasAny) return Specification.where(null);

        return (root, query, cb) -> {
            if (Long.class.equals(query.getResultType())) return null;

            List<Predicate> boostPreds = new ArrayList<>();
            if (preferredGroups != null && !preferredGroups.isEmpty()) {
                boostPreds.add(root.get("groupName").in(preferredGroups));
            }
            if (preferredAuthors != null && !preferredAuthors.isEmpty()) {
                boostPreds.add(root.get("author").in(preferredAuthors));
            }
            Predicate anyPreferred = cb.or(boostPreds.toArray(new Predicate[0]));
            var boost = cb.<Integer>selectCase().when(anyPreferred, 0).otherwise(1);
            query.orderBy(cb.asc(boost), cb.desc(root.get("scrapedAt")));
            return null;
        };
    }
}
