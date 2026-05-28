package com.jobsearcher.manager;

import com.jobsearcher.model.AbstractFilterState;
import com.jobsearcher.model.FilterActions;
import com.jobsearcher.model.FilterCompanies;
import com.jobsearcher.model.FilterLocations;
import com.jobsearcher.model.FilterSkills;
import com.jobsearcher.model.FilterSources;
import com.jobsearcher.model.FilterState;
import com.jobsearcher.model.FilterTitles;
import com.jobsearcher.repository.FilterActionsRepository;
import com.jobsearcher.repository.FilterCompaniesRepository;
import com.jobsearcher.repository.FilterLocationsRepository;
import com.jobsearcher.repository.FilterSkillsRepository;
import com.jobsearcher.repository.FilterSourcesRepository;
import com.jobsearcher.repository.FilterTitlesRepository;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

@Service
@Transactional
public class FilterStateManager {

    private final FilterTitlesRepository titlesRepo;
    private final FilterSkillsRepository skillsRepo;
    private final FilterLocationsRepository locationsRepo;
    private final FilterCompaniesRepository companiesRepo;
    private final FilterSourcesRepository sourcesRepo;
    private final FilterActionsRepository actionsRepo;

    public FilterStateManager(FilterTitlesRepository titlesRepo,
                              FilterSkillsRepository skillsRepo,
                              FilterLocationsRepository locationsRepo,
                              FilterCompaniesRepository companiesRepo,
                              FilterSourcesRepository sourcesRepo,
                              FilterActionsRepository actionsRepo) {
        this.titlesRepo = titlesRepo;
        this.skillsRepo = skillsRepo;
        this.locationsRepo = locationsRepo;
        this.companiesRepo = companiesRepo;
        this.sourcesRepo = sourcesRepo;
        this.actionsRepo = actionsRepo;
    }

    public Map<String, Boolean> findPreferredMap(String filterName) {
        List<? extends AbstractFilterState> rows = switch (filterName) {
            case "titles"    -> titlesRepo.findAll();
            case "skills"    -> skillsRepo.findAll();
            case "locations" -> locationsRepo.findAll();
            case "companies" -> companiesRepo.findAll();
            case "sources"   -> sourcesRepo.findAll();
            case "actions"   -> actionsRepo.findAll();
            default          -> List.of();
        };
        return rows.stream().collect(Collectors.toMap(
                AbstractFilterState::getValue,
                AbstractFilterState::isPreferred));
    }

    public Optional<FilterState> findById(String filterName) {
        return switch (filterName) {
            case "titles"    -> buildDto(filterName, titlesRepo.findAll());
            case "skills"    -> buildDto(filterName, skillsRepo.findAll());
            case "locations" -> buildDto(filterName, locationsRepo.findAll());
            case "companies" -> buildDto(filterName, companiesRepo.findAll());
            case "sources"   -> buildDto(filterName, sourcesRepo.findAll());
            case "actions"   -> buildDto(filterName, actionsRepo.findAll());
            default          -> Optional.empty();
        };
    }

    public List<String> findValues(String filterName) {
        List<? extends AbstractFilterState> rows = switch (filterName) {
            case "titles"    -> titlesRepo.findAll();
            case "skills"    -> skillsRepo.findAll();
            case "locations" -> locationsRepo.findAll();
            case "companies" -> companiesRepo.findAll();
            case "sources"   -> sourcesRepo.findAll();
            case "actions"   -> actionsRepo.findAll();
            default          -> List.of();
        };
        return rows.stream()
                .map(AbstractFilterState::getValue)
                .filter(v -> v != null && !v.isBlank())
                .sorted()
                .toList();
    }

    public FilterState save(FilterState fs) {
        String csv = fs.getValue();
        LocalDateTime updatedAt = fs.getUpdatedAt();
        boolean preferred = fs.isPreferred();
        switch (fs.getFilterName()) {
            case "titles"    -> merge(titlesRepo,    csv, updatedAt, preferred, FilterTitles::new);
            case "skills"    -> merge(skillsRepo,    csv, updatedAt, preferred, FilterSkills::new);
            case "locations" -> merge(locationsRepo, csv, updatedAt, preferred, FilterLocations::new);
            case "companies" -> merge(companiesRepo, csv, updatedAt, preferred, FilterCompanies::new);
            case "sources"   -> merge(sourcesRepo,   csv, updatedAt, preferred, FilterSources::new);
            case "actions"   -> merge(actionsRepo,   csv, updatedAt, preferred, FilterActions::new);
        }
        return fs;
    }

    public void deleteAll() {
        titlesRepo.deleteAll();
        skillsRepo.deleteAll();
        locationsRepo.deleteAll();
        companiesRepo.deleteAll();
        sourcesRepo.deleteAll();
        actionsRepo.deleteAll();
    }

    public void deleteByNameAndValue(String filterName, String value) {
        switch (filterName) {
            case "titles"    -> titlesRepo.findById(value).ifPresent(titlesRepo::delete);
            case "skills"    -> skillsRepo.findById(value).ifPresent(skillsRepo::delete);
            case "locations" -> locationsRepo.findById(value).ifPresent(locationsRepo::delete);
            case "companies" -> companiesRepo.findById(value).ifPresent(companiesRepo::delete);
            case "sources"   -> sourcesRepo.findById(value).ifPresent(sourcesRepo::delete);
            case "actions"   -> actionsRepo.findById(value).ifPresent(actionsRepo::delete);
        }
    }

    // Syncs the stored rows with the new set of values:
    // - rows whose value is no longer in the new set are deleted
    // - values not yet stored are inserted with the given preferred flag
    // - when no values were added or removed (set unchanged), updates preferred on rows that differ
    private <T extends AbstractFilterState> void merge(
            JpaRepository<T, String> repo,
            String csv,
            LocalDateTime updatedAt,
            boolean preferred,
            BiFunction<String, LocalDateTime, T> factory) {
        Set<String> newValues = parseValues(csv);
        List<T> existingRows = repo.findAll();
        Set<String> existingValues = existingRows.stream()
                .map(AbstractFilterState::getValue)
                .collect(Collectors.toSet());
        existingValues.stream()
                .filter(v -> !newValues.contains(v))
                .forEach(repo::deleteById);
        newValues.stream()
                .filter(v -> !existingValues.contains(v))
                .forEach(v -> {
                    T entity = factory.apply(v, updatedAt);
                    entity.setPreferred(preferred);
                    repo.save(entity);
                });
        if (newValues.equals(existingValues)) {
            existingRows.stream()
                    .filter(row -> row.isPreferred() != preferred)
                    .forEach(row -> {
                        row.setPreferred(preferred);
                        repo.save(row);
                    });
        }
    }

    private static Set<String> parseValues(String csv) {
        if (csv == null || csv.isBlank()) return Set.of();
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(v -> !v.isBlank())
                .collect(Collectors.toSet());
    }

    private Optional<FilterState> buildDto(String filterName, List<? extends AbstractFilterState> rows) {
        if (rows.isEmpty()) return Optional.empty();
        String joined = rows.stream()
                .map(AbstractFilterState::getValue)
                .sorted()
                .collect(Collectors.joining(","));
        LocalDateTime updatedAt = rows.stream()
                .map(AbstractFilterState::getUpdatedAt)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null);
        FilterState dto = new FilterState(filterName, joined, updatedAt);
        dto.setPreferred(rows.stream().anyMatch(AbstractFilterState::isPreferred));
        return Optional.of(dto);
    }
}
