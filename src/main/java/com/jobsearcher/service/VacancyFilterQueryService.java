package com.jobsearcher.service;

import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.Skill;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Builds the same {@link Specification}/{@link Sort} the {@code /vacancies} page itself uses (current
 * smart-filters + preferred-match boost ordering — see {@link VacancySpecService#build}/{@code
 * #buildPreferredBoost}), and exposes it as a plain paged read plus a "similar vacancies" lookup, so
 * an MCP tool (or any other non-Thymeleaf caller) sees exactly the vacancy set/order a human browsing
 * {@code /vacancies} would, without duplicating {@code VacanciesController}'s filter-resolution logic.
 * {@code VacanciesController} itself now delegates {@link #buildSpecWithPreferred} instead of keeping
 * its own copy.
 */
@Service
public class VacancyFilterQueryService {

    private static final String PROP_ACTIVE_FILTER = "active_vacancies_filter";
    private static final String PROP_HIDE_APPLIED_DELETED = "hide_applied_deleted";
    private static final String PROP_MIN_VECTOR_SCORE = "vector_score_min_filter";
    private static final String PROP_RECOMMENDED_FIRST = "recommended_first";

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_SIMILAR_CANDIDATES = 200;

    private final JobPostingManager jobPostingManager;
    private final FilterStateManager filterStateManager;
    private final JsPropertyManager jsPropertyManager;
    private final VacancySpecService specService;
    private final GeneratedCvManager generatedCvManager;

    public VacancyFilterQueryService(JobPostingManager jobPostingManager,
                                     FilterStateManager filterStateManager,
                                     JsPropertyManager jsPropertyManager,
                                     VacancySpecService specService,
                                     GeneratedCvManager generatedCvManager) {
        this.jobPostingManager = jobPostingManager;
        this.filterStateManager = filterStateManager;
        this.jsPropertyManager = jsPropertyManager;
        this.specService = specService;
        this.generatedCvManager = generatedCvManager;
    }

    public record ResolvedSpec(
        Specification<JobPosting> spec,
        Sort sort,
        List<String> preferredSkillNames,
        List<String> preferredTitleNames,
        List<String> preferredCompanyNames,
        List<String> preferredLocationNames,
        List<String> excludedLocationNames,
        List<String> preferredSubSourceNames
    ) {}

    public static List<String> resolveFilter(List<String> urlParam, List<String> dbValues) {
        return urlParam != null ? urlParam : dbValues;
    }

    public boolean isHideAppliedDeletedEnabled() {
        return jsPropertyManager.findById(PROP_HIDE_APPLIED_DELETED)
                .map(JsProperty::getValue)
                .map(Boolean::parseBoolean)
                .orElse(false);
    }

    public Specification<JobPosting> applyHideAppliedDeleted(Specification<JobPosting> spec, boolean hideAppliedDeleted) {
        return hideAppliedDeleted ? spec.and(specService.hideAppliedAndDismissed()) : spec;
    }

    /** The webapp's "Recommended first" header toggle (js_property {@value #PROP_RECOMMENDED_FIRST}); off by default. */
    public boolean isRecommendedFirstEnabled() {
        return jsPropertyManager.findById(PROP_RECOMMENDED_FIRST)
                .map(JsProperty::getValue)
                .map(Boolean::parseBoolean)
                .orElse(false);
    }

    /** See {@code VacanciesController}'s field of the same name — the "Showing N of M vacancies" global threshold. */
    public Integer getMinVectorScoreFilter() {
        return jsPropertyManager.findById(PROP_MIN_VECTOR_SCORE)
                .map(JsProperty::getValue)
                .filter(v -> v != null && !v.isBlank())
                .map(v -> { try { return Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return null; } })
                .orElse(null);
    }

    public Specification<JobPosting> applyMinVectorScore(Specification<JobPosting> spec, Integer minVectorScore) {
        return minVectorScore != null ? spec.and(specService.minVectorScore(minVectorScore)) : spec;
    }

    /**
     * Same spec+sort resolution {@code VacanciesController#vacancies}/{@code vacanciesJson} run: splits
     * each selected filter value into "preferred" (boosts sort order) vs. "regular" (a plain excluded-
     * value predicate, via the {@code "-value"} convention {@link VacancySpecService#build} expects)
     * based on the DB's per-value preferred flags, then combines {@link VacancySpecService#build} with
     * {@link VacancySpecService#buildPreferredBoost}.
     */
    public ResolvedSpec buildSpecWithPreferred(
            String keyword,
            List<String> selectedLocations,
            List<String> selectedCompanies,
            List<String> selectedTitleFilters,
            List<String> selectedSkills,
            List<String> selectedSources,
            List<String> selectedSubSources,
            List<String> selectedActions,
            FilterStateManager.AllFilterStates all) {

        Map<String, Boolean> skillsPreferredMap    = all.skillsPreferred().entrySet().stream()
                .collect(Collectors.toMap(e -> e.getKey().toLowerCase(), Map.Entry::getValue, (a, b) -> a || b));
        Map<String, Boolean> titlesPreferredMap    = all.titlesPreferred();
        Map<String, Boolean> companiesPreferredMap = all.companiesPreferred();
        Map<String, Boolean> locationsPreferredMap = all.locationsPreferred();
        Map<String, Boolean> subSourcesPreferredMap = all.subSourcesPreferred();

        List<String> preferredSkillNames    = new ArrayList<>();
        List<String> preferredTitleNames    = new ArrayList<>();
        List<String> preferredCompanyNames  = new ArrayList<>();
        List<String> preferredLocationNames = new ArrayList<>();
        List<String> preferredSubSourceNames = new ArrayList<>();
        List<String> regularSkills    = new ArrayList<>();
        List<String> regularTitles    = new ArrayList<>();
        List<String> regularCompanies = new ArrayList<>();
        List<String> regularLocations = new ArrayList<>();
        List<String> regularSubSources = new ArrayList<>();

        for (String skill : selectedSkills) {
            String lower = skill.toLowerCase();
            if (skillsPreferredMap.getOrDefault(lower, false)) {
                preferredSkillNames.add(lower);
            } else {
                regularSkills.add("-" + lower);
            }
        }
        for (String title : selectedTitleFilters) {
            if (titlesPreferredMap.getOrDefault(title, false)) {
                preferredTitleNames.add(title);
            } else {
                regularTitles.add("-" + title);
            }
        }
        for (String company : selectedCompanies) {
            if (companiesPreferredMap.getOrDefault(company, false)) {
                preferredCompanyNames.add(company);
            } else {
                regularCompanies.add(company);
            }
        }
        for (String location : selectedLocations) {
            if (locationsPreferredMap.getOrDefault(location, false)) {
                preferredLocationNames.add(location);
            } else {
                regularLocations.add(location);
            }
        }
        for (String subSource : selectedSubSources) {
            if (subSourcesPreferredMap.getOrDefault(subSource, false)) {
                preferredSubSourceNames.add(subSource);
            } else {
                regularSubSources.add(subSource);
            }
        }

        boolean anyMarked = jobPostingManager.existsMarked();
        boolean recommendedFirst = isRecommendedFirstEnabled();
        boolean hasBoost = anyMarked || recommendedFirst || !preferredSkillNames.isEmpty() || !preferredTitleNames.isEmpty()
                || !preferredCompanyNames.isEmpty() || !preferredLocationNames.isEmpty()
                || !preferredSubSourceNames.isEmpty();
        Sort sort = hasBoost ? Sort.unsorted() : Sort.by("discoveredAt").descending();
        Specification<JobPosting> spec =
                specService.build(keyword, regularLocations, regularCompanies, regularTitles,
                                  regularSkills, selectedSources, regularSubSources, selectedActions)
                           .and(specService.buildPreferredBoost(preferredSkillNames, preferredTitleNames,
                                                                preferredCompanyNames, preferredLocationNames,
                                                                preferredSubSourceNames, anyMarked, recommendedFirst));
        return new ResolvedSpec(spec, sort, preferredSkillNames, preferredTitleNames,
                preferredCompanyNames, preferredLocationNames, regularLocations, preferredSubSourceNames);
    }

    /** {@code generated_cvs.status}, or {@code "NONE"} when no row exists for the vacancy. */
    public record VacancyView(
        String jobId, String title, String company, List<String> locations,
        String source, String subSource, String salary, String url,
        LocalDateTime discoveredAt, boolean marked, LocalDateTime appliedAt, boolean dismissed,
        Integer cvMatchScore, Integer cvMatchVectorScore, String generatedCvStatus, boolean recommended,
        boolean imported
    ) {}

    private VacancyView toView(JobPosting job) {
        String cvStatus = generatedCvManager.findByJobId(job.getJobId())
                .map(cv -> cv.getStatus() == null ? "OK" : cv.getStatus())
                .orElse("NONE");
        return new VacancyView(job.getJobId(), job.getTitle(), job.getCompany(), job.getLocations(),
                job.getSource(), job.getSubSource(), job.getSalary(), job.getUrl(),
                job.getDiscoveredAt(), job.isMarked(), job.getAppliedAt(), job.isDismissed(),
                job.getCvMatchScore(), job.getCvMatchVectorScore(), cvStatus, job.isRecommended(),
                job.isImported());
    }

    /**
     * Page of vacancies exactly as {@code /vacancies} would show them: current smart-filters (unless
     * {@code useActiveSmartFilters=false}, which falls back to just {@code keywordOverride}/no filters —
     * same shape as {@code VacanciesController#vacanciesJson}'s {@code noFilters=true}), the "hide
     * applied & deleted"/min-vector-score global toggles, and the preferred-match boost sort order.
     * {@code onlyMarked}/{@code onlyWithoutCv} are additional MCP-only narrowing, ANDed on top (a
     * correlated {@code NOT EXISTS(generated_cvs...)} subquery for the latter, so pagination totals
     * stay correct instead of post-filtering an already-paged batch).
     */
    public Page<VacancyView> getFilteredVacancies(int page, int pageSize, Boolean useActiveSmartFilters,
            String keywordOverride, Boolean onlyMarked, Boolean onlyWithoutCv, Integer minVectorScoreOverride) {
        boolean useFilters = useActiveSmartFilters == null || useActiveSmartFilters;
        String keyword = keywordOverride != null ? keywordOverride
                : jsPropertyManager.findById(PROP_ACTIVE_FILTER).map(JsProperty::getValue).orElse("");
        int size = Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE);
        int pageIndex = Math.max(page, 0);

        Specification<JobPosting> spec;
        Sort sort;
        if (useFilters) {
            FilterStateManager.AllFilterStates all = filterStateManager.loadAll();
            List<String> selectedActions = VacancySpecService.resolveActions(
                    all.actionsValues().isEmpty() ? null : all.actionsValues());
            ResolvedSpec rs = buildSpecWithPreferred(keyword, all.locationsValues(), all.companiesValues(),
                    all.titlesValues(), all.skillsValues(), all.sourcesValues(), all.subSourcesValues(),
                    selectedActions, all);
            spec = rs.spec();
            sort = rs.sort();
        } else {
            spec = specService.build(keyword);
            sort = Sort.by("discoveredAt").descending();
        }

        boolean hideAppliedDeleted = isHideAppliedDeletedEnabled();
        Integer minVectorScore = minVectorScoreOverride != null ? minVectorScoreOverride : getMinVectorScoreFilter();
        spec = applyMinVectorScore(applyHideAppliedDeleted(spec, hideAppliedDeleted), minVectorScore);

        if (Boolean.TRUE.equals(onlyMarked)) {
            spec = spec.and((root, query, cb) -> cb.isTrue(root.get("marked")));
        }
        if (Boolean.TRUE.equals(onlyWithoutCv)) {
            spec = spec.and(this::notHasGeneratedCv);
        }

        Pageable pageable = PageRequest.of(pageIndex, size, sort);
        Page<JobPosting> jobPage = jobPostingManager.findAll(spec, pageable);
        List<VacancyView> views = jobPage.getContent().stream().map(this::toView).toList();
        return new PageImpl<>(views, pageable, jobPage.getTotalElements());
    }

    private Predicate notHasGeneratedCv(Root<JobPosting> root, CriteriaQuery<?> query, jakarta.persistence.criteria.CriteriaBuilder cb) {
        Subquery<Long> sq = query.subquery(Long.class);
        Root<GeneratedCv> cvRoot = sq.from(GeneratedCv.class);
        sq.select(cvRoot.get("id")).where(cb.equal(cvRoot.get("jobId"), root.get("jobId")));
        return cb.not(cb.exists(sq));
    }

    /** One similar-vacancy candidate, plus whether it already carries a usable ({@code OK} + PDF) Tailored CV that {@code cv_attach_to_vacancy} could copy. */
    public record SimilarVacancy(String jobId, String title, String company, LocalDateTime discoveredAt,
                                 String generatedCvStatus, boolean readyToAttach) {}

    /**
     * Vacancies whose title shares a significant word with {@code jobId}'s own title, OR whose company
     * matches, OR whose skill tags overlap — the same three signals the task spec calls for — ordered
     * most-recent-first and capped at {@code limit}. A vacancy already carrying a fully-rendered
     * {@code OK} CV (content + PDF, mirroring {@link GeneratedCvManager#findLatestWorking}'s own
     * "usable" definition) is flagged {@code readyToAttach=true}, the signal {@code cv_attach_to_vacancy}
     * uses to decide whether copying from it is safe.
     */
    public List<SimilarVacancy> findSimilar(String jobId, int limit) {
        JobPosting target = jobPostingManager.findByJobId(jobId).orElse(null);
        if (target == null) return List.of();

        Set<String> titleTokens = significantTitleTokens(target.getTitle());
        List<String> skillNames = target.getSkillEntities().stream().map(Skill::getName)
                .map(String::toLowerCase).distinct().toList();
        String company = target.getCompany();

        if (titleTokens.isEmpty() && skillNames.isEmpty() && (company == null || company.isBlank())) {
            return List.of();
        }

        Specification<JobPosting> spec = (root, query, cb) -> {
            List<Predicate> orPreds = new ArrayList<>();
            for (String token : titleTokens) {
                orPreds.add(cb.like(cb.lower(cb.coalesce(root.<String>get("title"), "")), "%" + token + "%"));
            }
            if (company != null && !company.isBlank()) {
                orPreds.add(cb.equal(cb.lower(root.get("company")), company.toLowerCase()));
            }
            if (!skillNames.isEmpty()) {
                Subquery<Long> sq = query.subquery(Long.class);
                Root<JobPosting> subRoot = sq.correlate(root);
                jakarta.persistence.criteria.ListJoin<JobPosting, Skill> skillJoin = subRoot.joinList("skills");
                sq.select(skillJoin.get("id")).where(cb.lower(skillJoin.get("name")).in(skillNames));
                orPreds.add(cb.exists(sq));
            }
            Predicate anyMatch = orPreds.isEmpty() ? cb.disjunction() : cb.or(orPreds.toArray(new Predicate[0]));
            return cb.and(anyMatch, cb.notEqual(root.get("jobId"), jobId));
        };

        Pageable pageable = PageRequest.of(0, Math.min(Math.max(limit, 1), MAX_SIMILAR_CANDIDATES),
                Sort.by("discoveredAt").descending());
        List<JobPosting> candidates = jobPostingManager.findAll(spec, pageable).getContent();

        int cap = Math.min(Math.max(limit, 1), MAX_SIMILAR_CANDIDATES);
        return candidates.stream().limit(cap).map(job -> {
            GeneratedCv cv = generatedCvManager.findByJobId(job.getJobId()).orElse(null);
            String status = cv == null ? "NONE" : (cv.getStatus() == null ? "OK" : cv.getStatus());
            boolean ready = cv != null && "OK".equals(status) && cv.getPdfBytes() != null && cv.getPdfBytes().length > 0;
            return new SimilarVacancy(job.getJobId(), job.getTitle(), job.getCompany(), job.getDiscoveredAt(), status, ready);
        }).toList();
    }

    private static final Set<String> TITLE_STOPWORDS = Set.of(
            "the", "and", "for", "with", "a", "an", "of", "in", "to", "senior", "junior", "middle",
            "lead", "developer", "engineer", "specialist");

    /** Lowercased title words of length >= 3 that aren't generic role-level stopwords, capped at 5 to bound the OR clause. */
    private Set<String> significantTitleTokens(String title) {
        if (title == null || title.isBlank()) return Set.of();
        Set<String> tokens = new LinkedHashSet<>();
        for (String word : title.toLowerCase().split("[^a-zA-Zа-яА-Я0-9+#.]+")) {
            if (word.length() >= 3 && !TITLE_STOPWORDS.contains(word)) {
                tokens.add(word);
                if (tokens.size() >= 5) break;
            }
        }
        return tokens.isEmpty() ? Collections.emptySet() : tokens;
    }
}
