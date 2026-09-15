package com.jobsearcher.manager;

import com.jobsearcher.model.AbstractFilterState;
import com.jobsearcher.model.FilterActions;
import com.jobsearcher.model.FilterCompanies;
import com.jobsearcher.model.FilterFbAuthors;
import com.jobsearcher.model.FilterFbGroups;
import com.jobsearcher.model.FilterLocations;
import com.jobsearcher.model.FilterSkills;
import com.jobsearcher.model.FilterSources;
import com.jobsearcher.model.FilterState;
import com.jobsearcher.model.FilterSubSources;
import com.jobsearcher.model.FilterTitles;
import com.jobsearcher.repository.FilterActionsRepository;
import com.jobsearcher.repository.FilterCompaniesRepository;
import com.jobsearcher.repository.FilterFbAuthorsRepository;
import com.jobsearcher.repository.FilterFbGroupsRepository;
import com.jobsearcher.repository.FilterLocationsRepository;
import com.jobsearcher.repository.FilterSkillsRepository;
import com.jobsearcher.repository.FilterSourcesRepository;
import com.jobsearcher.repository.FilterSubSourcesRepository;
import com.jobsearcher.repository.FilterTitlesRepository;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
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
    private final FilterSubSourcesRepository subSourcesRepo;
    private final FilterActionsRepository actionsRepo;
    private final FilterFbGroupsRepository fbGroupsRepo;
    private final FilterFbAuthorsRepository fbAuthorsRepo;
    private final JdbcTemplate jdbcTemplate;

    public FilterStateManager(FilterTitlesRepository titlesRepo,
                              FilterSkillsRepository skillsRepo,
                              FilterLocationsRepository locationsRepo,
                              FilterCompaniesRepository companiesRepo,
                              FilterSourcesRepository sourcesRepo,
                              FilterSubSourcesRepository subSourcesRepo,
                              FilterActionsRepository actionsRepo,
                              FilterFbGroupsRepository fbGroupsRepo,
                              FilterFbAuthorsRepository fbAuthorsRepo,
                              JdbcTemplate jdbcTemplate) {
        this.titlesRepo = titlesRepo;
        this.skillsRepo = skillsRepo;
        this.locationsRepo = locationsRepo;
        this.companiesRepo = companiesRepo;
        this.sourcesRepo = sourcesRepo;
        this.subSourcesRepo = subSourcesRepo;
        this.actionsRepo = actionsRepo;
        this.fbGroupsRepo = fbGroupsRepo;
        this.fbAuthorsRepo = fbAuthorsRepo;
        this.jdbcTemplate = jdbcTemplate;
    }

    public record SyncFilterEntry(String filterType, String value, boolean preferred, LocalDateTime updatedAt) {}

    private record FilterRow(String value, boolean preferred) {}

    public record AllFilterStates(
        List<String> titlesValues,    Map<String, Boolean> titlesPreferred,
        List<String> skillsValues,    Map<String, Boolean> skillsPreferred,
        List<String> companiesValues, Map<String, Boolean> companiesPreferred,
        List<String> locationsValues, Map<String, Boolean> locationsPreferred,
        List<String> sourcesValues,
        List<String> subSourcesValues, Map<String, Boolean> subSourcesPreferred,
        List<String> actionsValues
    ) {}

    public AllFilterStates loadAll() {
        Map<String, List<FilterRow>> byName = new java.util.HashMap<>();
        for (String name : List.of("titles", "skills", "companies", "locations", "sources", "subSources", "actions")) {
            byName.put(name, new ArrayList<>());
        }
        jdbcTemplate.query("""
                SELECT 'titles'    AS fn, value, preferred FROM filter_titles
                UNION ALL SELECT 'skills',    value, preferred FROM filter_skills
                UNION ALL SELECT 'locations', value, preferred FROM filter_locations
                UNION ALL SELECT 'companies', value, preferred FROM filter_companies
                UNION ALL SELECT 'sources',   value, preferred FROM filter_sources
                UNION ALL SELECT 'subSources', value, preferred FROM filter_sub_sources
                UNION ALL SELECT 'actions',   value, preferred FROM filter_actions
                """,
            rs -> {
                byName.get(rs.getString("fn")).add(
                    new FilterRow(rs.getString("value"), rs.getBoolean("preferred")));
            });
        return new AllFilterStates(
            toValues(byName.get("titles")),    toPreferredMap(byName.get("titles")),
            toValues(byName.get("skills")),    toPreferredMap(byName.get("skills")),
            toValues(byName.get("companies")), toPreferredMap(byName.get("companies")),
            toValues(byName.get("locations")), toPreferredMap(byName.get("locations")),
            toValues(byName.get("sources")),
            toValues(byName.get("subSources")), toPreferredMap(byName.get("subSources")),
            toValues(byName.get("actions"))
        );
    }

    private List<String> toValues(List<FilterRow> rows) {
        return rows.stream()
            .map(FilterRow::value)
            .filter(v -> v != null && !v.isBlank())
            .sorted()
            .toList();
    }

    private Map<String, Boolean> toPreferredMap(List<FilterRow> rows) {
        return rows.stream()
            .filter(r -> r.value() != null && !r.value().isBlank())
            .collect(Collectors.toMap(FilterRow::value, FilterRow::preferred, (a, b) -> a || b));
    }

    public Map<String, Boolean> findPreferredMap(String filterName) {
        List<? extends AbstractFilterState> rows = switch (filterName) {
            case "titles"     -> titlesRepo.findAll();
            case "skills"     -> skillsRepo.findAll();
            case "locations"  -> locationsRepo.findAll();
            case "companies"  -> companiesRepo.findAll();
            case "sources"    -> sourcesRepo.findAll();
            case "subSources" -> subSourcesRepo.findAll();
            case "actions"    -> actionsRepo.findAll();
            case "fbGroups"   -> fbGroupsRepo.findAll();
            case "fbAuthors"  -> fbAuthorsRepo.findAll();
            default           -> List.of();
        };
        return rows.stream().collect(Collectors.toMap(
                AbstractFilterState::getValue,
                AbstractFilterState::isPreferred));
    }

    public Optional<FilterState> findById(String filterName) {
        return switch (filterName) {
            case "titles"     -> buildDto(filterName, titlesRepo.findAll());
            case "skills"     -> buildDto(filterName, skillsRepo.findAll());
            case "locations"  -> buildDto(filterName, locationsRepo.findAll());
            case "companies"  -> buildDto(filterName, companiesRepo.findAll());
            case "sources"    -> buildDto(filterName, sourcesRepo.findAll());
            case "subSources" -> buildDto(filterName, subSourcesRepo.findAll());
            case "actions"    -> buildDto(filterName, actionsRepo.findAll());
            default           -> Optional.empty();
        };
    }

    public List<String> findValues(String filterName) {
        List<? extends AbstractFilterState> rows = switch (filterName) {
            case "titles"     -> titlesRepo.findAll();
            case "skills"     -> skillsRepo.findAll();
            case "locations"  -> locationsRepo.findAll();
            case "companies"  -> companiesRepo.findAll();
            case "sources"    -> sourcesRepo.findAll();
            case "subSources" -> subSourcesRepo.findAll();
            case "actions"    -> actionsRepo.findAll();
            case "fbGroups"   -> fbGroupsRepo.findAll();
            case "fbAuthors"  -> fbAuthorsRepo.findAll();
            default           -> List.of();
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
            case "titles"     -> merge(titlesRepo,     csv, updatedAt, preferred, FilterTitles::new);
            case "skills"     -> merge(skillsRepo,     csv, updatedAt, preferred, FilterSkills::new);
            case "locations"  -> merge(locationsRepo,  csv, updatedAt, preferred, FilterLocations::new);
            case "companies"  -> merge(companiesRepo,  csv, updatedAt, preferred, FilterCompanies::new);
            case "sources"    -> merge(sourcesRepo,    csv, updatedAt, preferred, FilterSources::new);
            case "subSources" -> merge(subSourcesRepo, csv, updatedAt, preferred, FilterSubSources::new);
            case "actions"    -> merge(actionsRepo,    csv, updatedAt, preferred, FilterActions::new);
        }
        return fs;
    }

    public List<SyncFilterEntry> loadAllForSync() {
        List<SyncFilterEntry> result = new ArrayList<>();
        jdbcTemplate.query("""
                SELECT 'titles'    AS fn, value, preferred, updated_at FROM filter_titles
                UNION ALL SELECT 'skills',    value, preferred, updated_at FROM filter_skills
                UNION ALL SELECT 'locations', value, preferred, updated_at FROM filter_locations
                UNION ALL SELECT 'companies', value, preferred, updated_at FROM filter_companies
                UNION ALL SELECT 'sources',   value, preferred, updated_at FROM filter_sources
                UNION ALL SELECT 'subSources', value, preferred, updated_at FROM filter_sub_sources
                UNION ALL SELECT 'actions',   value, preferred, updated_at FROM filter_actions
                """,
            rs -> {
                LocalDateTime updatedAt = rs.getTimestamp("updated_at") != null
                    ? rs.getTimestamp("updated_at").toLocalDateTime() : null;
                result.add(new SyncFilterEntry(
                    rs.getString("fn"),
                    rs.getString("value"),
                    rs.getBoolean("preferred"),
                    updatedAt));
            });
        return result;
    }

    public void addOrUpdateEntry(String filterName, String value, boolean preferred, LocalDateTime addedAt) {
        LocalDateTime ts = addedAt != null ? addedAt : LocalDateTime.now();
        switch (filterName) {
            case "titles"     -> upsertPreferred(titlesRepo,     value, preferred, ts, FilterTitles::new);
            case "skills"     -> upsertPreferred(skillsRepo,     value, preferred, ts, FilterSkills::new);
            case "locations"  -> upsertPreferred(locationsRepo,  value, preferred, ts, FilterLocations::new);
            case "companies"  -> upsertPreferred(companiesRepo,  value, preferred, ts, FilterCompanies::new);
            case "sources"    -> upsertPreferred(sourcesRepo,    value, preferred, ts, FilterSources::new);
            case "subSources" -> upsertPreferred(subSourcesRepo, value, preferred, ts, FilterSubSources::new);
            case "actions"    -> upsertPreferred(actionsRepo,    value, preferred, ts, FilterActions::new);
        }
    }

    private <T extends AbstractFilterState> void upsertPreferred(
            JpaRepository<T, String> repo, String value, boolean preferred,
            LocalDateTime ts, BiFunction<String, LocalDateTime, T> factory) {
        Optional<T> existing = repo.findById(value);
        if (existing.isEmpty()) {
            T e = factory.apply(value, ts);
            e.setPreferred(preferred);
            repo.save(e);
        } else if (existing.get().isPreferred() != preferred) {
            existing.get().setPreferred(preferred);
            repo.save(existing.get());
        }
    }

    public void deleteAll() {
        titlesRepo.deleteAll();
        skillsRepo.deleteAll();
        locationsRepo.deleteAll();
        companiesRepo.deleteAll();
        sourcesRepo.deleteAll();
        subSourcesRepo.deleteAll();
        actionsRepo.deleteAll();
    }

    public void deleteByNameAndValue(String filterName, String value) {
        switch (filterName) {
            case "titles"     -> titlesRepo.findById(value).ifPresent(titlesRepo::delete);
            case "skills"     -> skillsRepo.findById(value).ifPresent(skillsRepo::delete);
            case "locations"  -> locationsRepo.findById(value).ifPresent(locationsRepo::delete);
            case "companies"  -> companiesRepo.findById(value).ifPresent(companiesRepo::delete);
            case "sources"    -> sourcesRepo.findById(value).ifPresent(sourcesRepo::delete);
            case "subSources" -> subSourcesRepo.findById(value).ifPresent(subSourcesRepo::delete);
            case "actions"    -> actionsRepo.findById(value).ifPresent(actionsRepo::delete);
            case "fbGroups"   -> fbGroupsRepo.findById(value).ifPresent(fbGroupsRepo::delete);
            case "fbAuthors"  -> fbAuthorsRepo.findById(value).ifPresent(fbAuthorsRepo::delete);
        }
    }

    /**
     * Forces pending JPA writes (adds/removes above) out to the database immediately, instead of
     * leaving them queued until transaction commit. {@link #loadAllForSync()} reads via a raw
     * {@link JdbcTemplate} query on the same connection/transaction, which does NOT trigger
     * Hibernate's auto-flush the way a JPQL/Criteria query would — so a sync round-trip that
     * writes then immediately reads back the authoritative state (see SyncService#applyFilterChanges
     * / #buildFilterEntries) would otherwise see stale pre-write rows, e.g. echoing back a value
     * Android just asked to delete and silently reviving it on the device.
     */
    public void flush() {
        titlesRepo.flush();
        skillsRepo.flush();
        locationsRepo.flush();
        companiesRepo.flush();
        sourcesRepo.flush();
        subSourcesRepo.flush();
        actionsRepo.flush();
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
