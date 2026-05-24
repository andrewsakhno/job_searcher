package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Service
public class VacancySpecService {

    private static final List<String> FILTER_FIELDS = List.of("title", "company", "skills", "location");

    private final JobSearcherProperties properties;

    public VacancySpecService(JobSearcherProperties properties) {
        this.properties = properties;
    }

    public Specification<JobPosting> build(String keyword, boolean smartFilter) {
        List<Specification<JobPosting>> specs = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            String pattern = "%" + keyword.toLowerCase() + "%";
            specs.add((root, query, cb) -> cb.like(cb.lower(root.get("title")), pattern));
        }

        if (smartFilter) {
            String filterStr = properties.getSearch().getFilter();
            if (filterStr != null && !filterStr.isBlank()) {
                List<String> tokens = Arrays.stream(filterStr.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isBlank())
                        .toList();

                List<String> included = tokens.stream()
                        .filter(t -> !t.startsWith("-"))
                        .map(String::toLowerCase)
                        .toList();

                List<String> excluded = tokens.stream()
                        .filter(t -> t.startsWith("-"))
                        .map(t -> t.substring(1).toLowerCase())
                        .toList();

                if (!included.isEmpty()) {
                    specs.add((root, query, cb) -> {
                        List<Predicate> predicates = new ArrayList<>();
                        for (String term : included) {
                            String pattern = "\\b" + term + "\\b";
                            for (String field : FILTER_FIELDS) {
                                predicates.add(cb.isTrue(cb.function(
                                        "regexp_like", Boolean.class,
                                        cb.lower(cb.coalesce(root.get(field), "")),
                                        cb.literal(pattern))));
                            }
                        }
                        return cb.or(predicates.toArray(new Predicate[0]));
                    });
                }

                for (String term : excluded) {
                    String pattern = "\\b" + term + "\\b";
                    specs.add((root, query, cb) -> {
                        List<Predicate> exPredicates = new ArrayList<>();
                        for (String field : FILTER_FIELDS) {
                            exPredicates.add(cb.isTrue(cb.function(
                                    "regexp_like", Boolean.class,
                                    cb.lower(cb.coalesce(root.get(field), "")),
                                    cb.literal(pattern))));
                        }
                        return cb.not(cb.or(exPredicates.toArray(new Predicate[0])));
                    });
                }
            }
        }

        return specs.stream().reduce(Specification.where(null), Specification::and);
    }

    public Specification<JobPosting> buildWithSince(String keyword, boolean smartFilter, long sinceEpochMs) {
        LocalDateTime since = LocalDateTime.ofInstant(Instant.ofEpochMilli(sinceEpochMs), ZoneId.systemDefault());
        return build(keyword, smartFilter)
                .and((root, query, cb) -> cb.greaterThanOrEqualTo(root.get("discoveredAt"), since));
    }
}
