package com.jobsearcher.web;

import com.jobsearcher.config.VacanciesColumnsConfig;
import com.jobsearcher.manager.AppliedVacancyManager;
import com.jobsearcher.manager.ApplyFlowManager;
import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.GeneratedCoverLetterManager;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.ApplyFlow;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.scraper.JobScraper;
import com.jobsearcher.service.AtsPlatformDetector;
import com.jobsearcher.service.CvMatchService;
import com.jobsearcher.service.PreferredMatchService;
import com.jobsearcher.service.RateLimiterService;
import com.jobsearcher.service.VacancyDeviationService;
import com.jobsearcher.service.VacancyFacetCacheService;
import com.jobsearcher.service.VacancySpecService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Controller
public class VacanciesController {

    private static final Logger log = LoggerFactory.getLogger(VacanciesController.class);

    private static final String PROP_ACTIVE_FILTER = "active_vacancies_filter";
    private static final String PROP_HIDE_APPLIED_DELETED = "hide_applied_deleted";
    private static final String PROP_MIN_VECTOR_SCORE = "vector_score_min_filter";

    private final JobPostingManager jobPostingManager;
    private final AppliedVacancyManager appliedVacancyManager;
    private final JsPropertyManager jsPropertyManager;
    private final VacancySpecService specService;
    private final VacancyFacetCacheService facetCacheService;
    private final FilterStateManager filterStateManager;
    private final VacanciesColumnsConfig columnsConfig;
    private final CvMatchService cvMatchService;
    private final VacancyDeviationService vacancyDeviationService;
    private final PreferredMatchService preferredMatchService;
    private final GeneratedCvManager generatedCvManager;
    private final GeneratedCoverLetterManager generatedCoverLetterManager;
    private final RateLimiterService rateLimiterService;
    private final ApplyFlowManager applyFlowManager;
    private final AtsPlatformDetector atsPlatformDetector;
    private final Set<String> refreshableSources;
    private final Set<String> allScraperNames;

    public VacanciesController(JobPostingManager jobPostingManager,
                               AppliedVacancyManager appliedVacancyManager,
                               JsPropertyManager jsPropertyManager,
                               VacancySpecService specService,
                               VacancyFacetCacheService facetCacheService,
                               FilterStateManager filterStateManager,
                               VacanciesColumnsConfig columnsConfig,
                               CvMatchService cvMatchService,
                               VacancyDeviationService vacancyDeviationService,
                               PreferredMatchService preferredMatchService,
                               GeneratedCvManager generatedCvManager,
                               GeneratedCoverLetterManager generatedCoverLetterManager,
                               RateLimiterService rateLimiterService,
                               ApplyFlowManager applyFlowManager,
                               AtsPlatformDetector atsPlatformDetector,
                               List<JobScraper> scrapers) {
        this.jobPostingManager = jobPostingManager;
        this.appliedVacancyManager = appliedVacancyManager;
        this.jsPropertyManager = jsPropertyManager;
        this.specService = specService;
        this.facetCacheService = facetCacheService;
        this.filterStateManager = filterStateManager;
        this.columnsConfig = columnsConfig;
        this.cvMatchService = cvMatchService;
        this.vacancyDeviationService = vacancyDeviationService;
        this.preferredMatchService = preferredMatchService;
        this.generatedCvManager = generatedCvManager;
        this.generatedCoverLetterManager = generatedCoverLetterManager;
        this.rateLimiterService = rateLimiterService;
        this.applyFlowManager = applyFlowManager;
        this.atsPlatformDetector = atsPlatformDetector;
        this.refreshableSources = scrapers.stream()
                .filter(JobScraper::isRefreshAvailable)
                .map(JobScraper::getName)
                .collect(Collectors.toSet());
        this.allScraperNames = scrapers.stream()
                .map(JobScraper::getName)
                .collect(Collectors.toSet());
    }

    private static List<String> resolveFilter(List<String> urlParam, List<String> dbValues) {
        return urlParam != null ? urlParam : dbValues;
    }

    private boolean isHideAppliedDeletedEnabled() {
        return jsPropertyManager.findById(PROP_HIDE_APPLIED_DELETED)
                .map(JsProperty::getValue)
                .map(Boolean::parseBoolean)
                .orElse(false);
    }

    private Specification<JobPosting> applyHideAppliedDeleted(Specification<JobPosting> spec, boolean hideAppliedDeleted) {
        return hideAppliedDeleted ? spec.and(specService.hideAppliedAndDismissed()) : spec;
    }

    /**
     * The "Showing N of M vacancies" min vector-score filter — a single global threshold (not a
     * per-column filter, so it lives as a {@code JsProperty} like {@link #PROP_HIDE_APPLIED_DELETED}
     * rather than in {@code FilterStateManager}) persisted from the numeric stepper next to the
     * vacancy count. Blank/unparseable stored values mean "no filter".
     */
    private Integer getMinVectorScoreFilter() {
        return jsPropertyManager.findById(PROP_MIN_VECTOR_SCORE)
                .map(JsProperty::getValue)
                .filter(v -> v != null && !v.isBlank())
                .map(v -> { try { return Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return null; } })
                .orElse(null);
    }

    private Specification<JobPosting> applyMinVectorScore(Specification<JobPosting> spec, Integer minVectorScore) {
        return minVectorScore != null ? spec.and(specService.minVectorScore(minVectorScore)) : spec;
    }

    private record CvMatchQueueInfo(Set<String> queuedJobIds, Map<String, String> tooltips) {}

    private CvMatchQueueInfo computeCvMatchQueueInfo() {
        List<CvMatchService.QueueItem> items = cvMatchService.queueSnapshot();
        Set<String> queuedJobIds = new java.util.HashSet<>();
        Map<String, String> tooltips = new java.util.HashMap<>();
        for (var item : items) {
            queuedJobIds.add(item.jobId());
            long m = item.etaSeconds() / 60;
            long s = item.etaSeconds() % 60;
            String eta = m > 0 ? m + "m " + s + "s" : s + "s";
            tooltips.put(item.jobId(), item.position() + " job(s) ahead, ~" + eta + " remaining");
        }
        return new CvMatchQueueInfo(queuedJobIds, tooltips);
    }

    /**
     * jobIds whose apply page's ATS platform (resolved via {@link AtsPlatformDetector}) is one of
     * {@code platformKeys} — the shared lookup behind every per-job apply-flow readiness set below
     * (NO_FLOW/ACTIVE/BROKEN), so each only needs to say which platform keys it cares about.
     */
    private Set<String> computeJobIdsForPlatformKeys(List<JobPosting> jobs, Set<String> platformKeys) {
        if (platformKeys.isEmpty()) return Set.of();
        Set<String> jobIds = new java.util.HashSet<>();
        for (JobPosting job : jobs) {
            if (job.getUrl() == null) continue;
            String host;
            try {
                host = java.net.URI.create(job.getUrl()).getHost();
            } catch (Exception e) {
                continue;
            }
            if (host != null && platformKeys.contains(atsPlatformDetector.resolvePlatformKey(host))) {
                jobIds.add(job.getJobId());
            }
        }
        return jobIds;
    }

    /**
     * jobIds whose apply page's ATS platform is currently flagged {@code NO_FLOW} (an external model
     * gave up auto-applying on it, or nothing was ever recorded) — drives the "Record" button's
     * inverted red styling so it's obvious at a glance which vacancies need a manual recording.
     */
    private Set<String> computeNoFlowJobIds(List<JobPosting> jobs) {
        Set<String> noFlowPlatformKeys = applyFlowManager.findNoFlow().stream()
                .map(ApplyFlow::getPlatformKey)
                .collect(Collectors.toSet());
        return computeJobIdsForPlatformKeys(jobs, noFlowPlatformKeys);
    }

    /**
     * jobIds whose apply page's ATS platform has a working (ACTIVE) recorded flow — drives the
     * vacancies table's green "⚡ Ready" badge, the signal that one-click auto-apply is safe to run.
     */
    private Set<String> computeActiveFlowJobIds(List<JobPosting> jobs) {
        return computeJobIdsForPlatformKeys(jobs, applyFlowManager.activePlatformKeys());
    }

    /**
     * jobId -> the step index its platform's flow broke on. Drives the orange "⚠️ Needs Repair" badge;
     * its keySet is the "which jobs are broken" set, and the value lets the badge's quick-repair action
     * resume recording from the broken step instead of from scratch (see {@code
     * ApplyFlowManager#startRecording}'s {@code resumeFromStepIndex}).
     */
    private Map<String, Integer> computeBrokenFlowStepIndexByJobId(List<JobPosting> jobs) {
        Map<String, Integer> byPlatformKey = applyFlowManager.brokenPlatformKeysWithStepIndex();
        if (byPlatformKey.isEmpty()) return Map.of();
        Map<String, Integer> result = new java.util.HashMap<>();
        for (JobPosting job : jobs) {
            if (job.getUrl() == null) continue;
            String host;
            try {
                host = java.net.URI.create(job.getUrl()).getHost();
            } catch (Exception e) {
                continue;
            }
            if (host == null) continue;
            Integer stepIndex = byPlatformKey.get(atsPlatformDetector.resolvePlatformKey(host));
            if (stepIndex != null) result.put(job.getJobId(), stepIndex);
        }
        return result;
    }

    private Set<String> computeDeviationQueuedJobIds() {
        Set<String> queuedJobIds = new java.util.HashSet<>();
        for (var item : vacancyDeviationService.queueSnapshot()) {
            queuedJobIds.add(item.jobId());
        }
        return queuedJobIds;
    }

    private Set<String> computePreferredHighlightJobIds(List<JobPosting> jobs,
            List<String> preferredCompanies, List<String> preferredLocations,
            List<String> preferredTitles, List<String> preferredSkills) {
        if (preferredCompanies.isEmpty() && preferredLocations.isEmpty()
                && preferredTitles.isEmpty() && preferredSkills.isEmpty()) return Set.of();
        LocalDate today = LocalDate.now();
        return jobs.stream()
            .filter(job -> {
                if (job.getDiscoveredAt() == null) return false;
                long ageDays = ChronoUnit.DAYS.between(job.getDiscoveredAt().toLocalDate(), today);
                return ageDays <= 3 && preferredMatchService.matches(job, preferredCompanies, preferredLocations, preferredTitles, preferredSkills);
            })
            .map(JobPosting::getJobId)
            .collect(Collectors.toSet());
    }

    private Set<String> computePreferredTitleMatchJobIds(List<JobPosting> jobs, List<String> preferredTitles) {
        if (preferredTitles.isEmpty()) return Set.of();
        return jobs.stream()
            .filter(job -> {
                if (job.getTitle() == null) return false;
                String titleLower = job.getTitle().toLowerCase();
                for (String t : preferredTitles) if (titleLower.contains(t.toLowerCase())) return true;
                return false;
            })
            .map(JobPosting::getJobId)
            .collect(Collectors.toSet());
    }

    private record ResolvedSpec(
        Specification<JobPosting> spec,
        Sort sort,
        List<String> preferredSkillNames,
        List<String> preferredTitleNames,
        List<String> preferredCompanyNames,
        List<String> preferredLocationNames,
        List<String> excludedLocationNames,
        List<String> preferredSubSourceNames
    ) {}

    private ResolvedSpec buildSpecWithPreferred(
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
        boolean hasBoost = anyMarked || !preferredSkillNames.isEmpty() || !preferredTitleNames.isEmpty()
                || !preferredCompanyNames.isEmpty() || !preferredLocationNames.isEmpty()
                || !preferredSubSourceNames.isEmpty();
        Sort sort = hasBoost ? Sort.unsorted() : Sort.by("discoveredAt").descending();
        Specification<JobPosting> spec =
                specService.build(keyword, regularLocations, regularCompanies, regularTitles,
                                  regularSkills, selectedSources, regularSubSources, selectedActions)
                           .and(specService.buildPreferredBoost(preferredSkillNames, preferredTitleNames,
                                                                preferredCompanyNames, preferredLocationNames,
                                                                preferredSubSourceNames, anyMarked));
        return new ResolvedSpec(spec, sort, preferredSkillNames, preferredTitleNames,
                preferredCompanyNames, preferredLocationNames, regularLocations, preferredSubSourceNames);
    }

    @GetMapping("/")
    public String index() {
        return "redirect:/vacancies";
    }

    @GetMapping("/vacancies")
    public String vacancies(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "locations", required = false) List<String> locations,
            @RequestParam(name = "companies", required = false) List<String> companies,
            @RequestParam(name = "titles",    required = false) List<String> titles,
            @RequestParam(name = "skills",    required = false) List<String> skills,
            @RequestParam(name = "sources",   required = false) List<String> sources,
            @RequestParam(name = "subSources", required = false) List<String> subSources,
            @RequestParam(name = "actions",   required = false) List<String> actions,
            Model model
    ) {
        if (keyword != null) {
            jsPropertyManager.save(new JsProperty(PROP_ACTIVE_FILTER, keyword));
        } else {
            keyword = jsPropertyManager.findById(PROP_ACTIVE_FILTER).map(JsProperty::getValue).orElse("");
        }

        FilterStateManager.AllFilterStates all = filterStateManager.loadAll();
        List<String> selectedLocations    = resolveFilter(locations, all.locationsValues());
        List<String> selectedCompanies    = resolveFilter(companies, all.companiesValues());
        List<String> selectedTitleFilters = resolveFilter(titles,    all.titlesValues());
        List<String> selectedSkills       = resolveFilter(skills,    all.skillsValues());
        List<String> selectedSources      = resolveFilter(sources,   all.sourcesValues());
        List<String> selectedSubSources   = resolveFilter(subSources, all.subSourcesValues());

        List<String> dbActions = all.actionsValues();
        List<String> effectiveActions = actions != null ? actions : (dbActions.isEmpty() ? null : dbActions);
        List<String> selectedActions  = VacancySpecService.resolveActions(effectiveActions);
        List<String> actionsUrlParam  = effectiveActions != null ? effectiveActions : List.of();

        ResolvedSpec rs = buildSpecWithPreferred(keyword, selectedLocations, selectedCompanies,
                selectedTitleFilters, selectedSkills, selectedSources, selectedSubSources, selectedActions, all);

        boolean hideAppliedDeleted = isHideAppliedDeletedEnabled();
        Integer minVectorScore = getMinVectorScoreFilter();
        Specification<JobPosting> spec = applyMinVectorScore(applyHideAppliedDeleted(rs.spec(), hideAppliedDeleted), minVectorScore);
        Pageable pageable = PageRequest.of(page, 20, rs.sort());
        var jobPage = jobPostingManager.findAll(spec, pageable);

        log.debug("[vacancies] repo: page={}/{}", jobPage.getNumberOfElements(), jobPage.getTotalElements());

        List<String> allLocations = facetCacheService.distinctLocations(keyword).stream()
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        List<String> allCompanies = facetCacheService.distinctCompanies(keyword).stream()
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        List<String> allSources = Stream.concat(
                        facetCacheService.distinctSources(keyword).stream(),
                        allScraperNames.stream())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();

        List<String> allSkillsSorted = facetCacheService.distinctSkills(keyword).stream()
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        List<String> allSubSources = facetCacheService.distinctSubSources(keyword).stream()
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();

        model.addAttribute("jobs", jobPage);
        model.addAttribute("keyword", keyword);
        model.addAttribute("hideAppliedDeleted", hideAppliedDeleted);
        model.addAttribute("currentPage", page);
        model.addAttribute("totalPages", jobPage.getTotalPages());
        model.addAttribute("allLocations", allLocations);
        model.addAttribute("allCompanies", allCompanies);
        model.addAttribute("allSkills", allSkillsSorted);
        model.addAttribute("allSources", allSources);
        model.addAttribute("allSubSources", allSubSources);
        model.addAttribute("selectedLocations", selectedLocations);
        model.addAttribute("selectedCompanies", selectedCompanies);
        model.addAttribute("selectedTitleFilters", selectedTitleFilters);
        model.addAttribute("selectedSkills", selectedSkills);
        model.addAttribute("selectedSources", selectedSources);
        model.addAttribute("selectedSubSources", selectedSubSources);
        model.addAttribute("selectedActions", selectedActions);
        model.addAttribute("preferredSkillNames",    rs.preferredSkillNames());
        model.addAttribute("preferredTitleNames",    rs.preferredTitleNames());
        model.addAttribute("preferredCompanyNames",  rs.preferredCompanyNames());
        model.addAttribute("preferredLocationNames", rs.preferredLocationNames());
        model.addAttribute("excludedLocationNames",  rs.excludedLocationNames());
        model.addAttribute("preferredSubSourceNames", rs.preferredSubSourceNames());
        model.addAttribute("actionsUrlParam", actionsUrlParam);
        model.addAttribute("preferredHighlightJobIds", computePreferredHighlightJobIds(
            jobPage.getContent(),
            rs.preferredCompanyNames(), rs.preferredLocationNames(),
            rs.preferredTitleNames(), rs.preferredSkillNames()));
        model.addAttribute("preferredTitleMatchJobIds", computePreferredTitleMatchJobIds(
            jobPage.getContent(), rs.preferredTitleNames()));
        model.addAttribute("appliedCompanies", appliedVacancyManager.findAppliedCompaniesLower());
        model.addAttribute("deviationQueuedJobIds", computeDeviationQueuedJobIds());
        model.addAttribute("noFlowJobIds", computeNoFlowJobIds(jobPage.getContent()));
        model.addAttribute("activeFlowJobIds", computeActiveFlowJobIds(jobPage.getContent()));
        Map<String, Integer> brokenFlowStepIndexByJobId = computeBrokenFlowStepIndexByJobId(jobPage.getContent());
        model.addAttribute("brokenFlowJobIds", brokenFlowStepIndexByJobId.keySet());
        model.addAttribute("brokenFlowStepIndexByJobId", brokenFlowStepIndexByJobId);

        Map<String, Boolean> columnVisibility = new java.util.HashMap<>();
        for (var col : columnsConfig.getColumns()) {
            columnVisibility.put(col.getTitle(), col.isVisible());
        }
        model.addAttribute("columnVisibility", columnVisibility);
        model.addAttribute("refreshableSources", refreshableSources);
        CvMatchQueueInfo cvMatchQueueInfo = computeCvMatchQueueInfo();
        model.addAttribute("cvMatchQueuedJobIds", cvMatchQueueInfo.queuedJobIds());
        model.addAttribute("cvMatchQueueTooltips", cvMatchQueueInfo.tooltips());
        model.addAttribute("generatedCvJobIds", generatedCvManager.findAllJobIds());
        model.addAttribute("errorCvJobIds", generatedCvManager.findErrorJobIds());
        model.addAttribute("atsWarningCvJobIds", generatedCvManager.findAtsWarningJobIds());
        model.addAttribute("needsInputCvJobIds", generatedCvManager.findNeedsInputJobIds());
        model.addAttribute("generatingCvJobIds", rateLimiterService.queuedJobIds(RateLimiterService.RequestType.CV_GENERATE));
        model.addAttribute("generatedCoverLetterJobIds", generatedCoverLetterManager.findAllJobIds());
        model.addAttribute("errorCoverLetterJobIds", generatedCoverLetterManager.findErrorJobIds());
        model.addAttribute("atsWarningCoverLetterJobIds", generatedCoverLetterManager.findAtsWarningJobIds());
        model.addAttribute("generatingCoverLetterJobIds", rateLimiterService.queuedJobIds(RateLimiterService.RequestType.COVER_LETTER_GENERATE));
        CvMatchService.Thresholds thresholds = cvMatchService.getThresholds();
        model.addAttribute("cvMatchThresholdGreen", thresholds.green());
        model.addAttribute("cvMatchThresholdYellowLow", thresholds.yellowLow());
        model.addAttribute("cvMatchThresholdYellowHigh", thresholds.yellowHigh());

        int compactDays = jsPropertyManager.findById("compact_days")
                .map(JsProperty::getValue)
                .map(v -> { try { int i = Integer.parseInt(v); return i > 0 ? i : 10; } catch (Exception e) { return 10; } })
                .orElse(10);
        model.addAttribute("compactDays", compactDays);

        int purgeArchiveDays = jsPropertyManager.findById("purge_archive_days")
                .map(JsProperty::getValue)
                .map(v -> { try { int i = Integer.parseInt(v); return i > 0 ? i : 60; } catch (Exception e) { return 60; } })
                .orElse(60);
        model.addAttribute("purgeArchiveDays", purgeArchiveDays);
        model.addAttribute("minVectorScoreFilter", minVectorScore);

        return "vacancies";
    }

    @GetMapping("/vacancy")
    public String singleVacancy(@RequestParam String id, Model model) {
        JobPosting job = jobPostingManager.findByJobId(id)
                .or(() -> jobPostingManager.findArchivedByJobId(id).map(a -> a.toJobPosting()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("job", job);
        model.addAttribute("refreshableSources", refreshableSources);
        return "vacancy";
    }

    @GetMapping("/api/vacancies/page")
    public ResponseEntity<?> vacanciesJson(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "locations", required = false) List<String> locations,
            @RequestParam(name = "companies", required = false) List<String> companies,
            @RequestParam(name = "titles",    required = false) List<String> titles,
            @RequestParam(name = "skills",    required = false) List<String> skills,
            @RequestParam(name = "sources",   required = false) List<String> sources,
            @RequestParam(name = "subSources", required = false) List<String> subSources,
            @RequestParam(name = "actions",   required = false) List<String> actions,
            @RequestParam(defaultValue = "false") boolean noFilters
    ) {
        if (keyword != null) {
            jsPropertyManager.save(new JsProperty(PROP_ACTIVE_FILTER, keyword));
        } else {
            keyword = jsPropertyManager.findById(PROP_ACTIVE_FILTER).map(JsProperty::getValue).orElse("");
        }

        boolean hideAppliedDeleted = isHideAppliedDeletedEnabled();
        Integer minVectorScore = getMinVectorScoreFilter();
        Page<JobPosting> jobPage;
        ResolvedSpec rs = null;
        if (noFilters) {
            Pageable pageable = PageRequest.of(page, 20, Sort.by("discoveredAt").descending());
            Specification<JobPosting> spec = applyMinVectorScore(
                    applyHideAppliedDeleted(specService.build(keyword), hideAppliedDeleted), minVectorScore);
            jobPage = jobPostingManager.findAll(spec, pageable);
        } else {
            FilterStateManager.AllFilterStates all = filterStateManager.loadAll();
            List<String> selectedLocations    = resolveFilter(locations, all.locationsValues());
            List<String> selectedCompanies    = resolveFilter(companies, all.companiesValues());
            List<String> selectedTitleFilters = resolveFilter(titles,    all.titlesValues());
            List<String> selectedSkills       = resolveFilter(skills,    all.skillsValues());
            List<String> selectedSources      = resolveFilter(sources,   all.sourcesValues());
            List<String> selectedSubSources   = resolveFilter(subSources, all.subSourcesValues());
            List<String> dbActions2 = all.actionsValues();
            List<String> effectiveActions = actions != null ? actions : (dbActions2.isEmpty() ? null : dbActions2);
            List<String> selectedActions = VacancySpecService.resolveActions(effectiveActions);

            rs = buildSpecWithPreferred(keyword, selectedLocations, selectedCompanies,
                    selectedTitleFilters, selectedSkills, selectedSources, selectedSubSources, selectedActions, all);
            Pageable pageable = PageRequest.of(page, 20, rs.sort());
            Specification<JobPosting> spec = applyMinVectorScore(
                    applyHideAppliedDeleted(rs.spec(), hideAppliedDeleted), minVectorScore);
            jobPage = jobPostingManager.findAll(spec, pageable);
        }

        Set<String> preferredHighlightJobIds = (rs != null)
            ? computePreferredHighlightJobIds(jobPage.getContent(),
                rs.preferredCompanyNames(), rs.preferredLocationNames(),
                rs.preferredTitleNames(), rs.preferredSkillNames())
            : Set.of();
        Set<String> preferredTitleJobIds = (rs != null)
            ? computePreferredTitleMatchJobIds(jobPage.getContent(), rs.preferredTitleNames())
            : Set.of();

        Map<String, Boolean> columnVisibility = new java.util.HashMap<>();
        for (var col : columnsConfig.getColumns()) {
            columnVisibility.put(col.getTitle(), col.isVisible());
        }

        CvMatchQueueInfo cvMatchQueueInfo = computeCvMatchQueueInfo();
        Map<String, Integer> brokenFlowStepIndexByJobId = computeBrokenFlowStepIndexByJobId(jobPage.getContent());
        return ResponseEntity.ok(new VacanciesPageResponse(
            PageData.of(jobPage),
            new FacetOptions(List.of(), List.of(), List.of(), List.of()),
            preferredHighlightJobIds,
            preferredTitleJobIds,
            appliedVacancyManager.findAppliedCompaniesLower(),
            rs != null ? rs.preferredCompanyNames()   : List.of(),
            rs != null ? rs.preferredLocationNames()  : List.of(),
            rs != null ? rs.preferredSkillNames()     : List.of(),
            rs != null ? rs.excludedLocationNames()   : List.of(),
            rs != null ? rs.preferredTitleNames()     : List.of(),
            rs != null ? rs.preferredSubSourceNames() : List.of(),
            columnVisibility,
            refreshableSources,
            cvMatchQueueInfo.queuedJobIds(),
            cvMatchQueueInfo.tooltips(),
            cvMatchService.getThresholds(),
            generatedCvManager.findAllJobIds(),
            generatedCvManager.findErrorJobIds(),
            generatedCvManager.findAtsWarningJobIds(),
            generatedCvManager.findNeedsInputJobIds(),
            rateLimiterService.queuedJobIds(RateLimiterService.RequestType.CV_GENERATE),
            generatedCoverLetterManager.findAllJobIds(),
            generatedCoverLetterManager.findErrorJobIds(),
            generatedCoverLetterManager.findAtsWarningJobIds(),
            rateLimiterService.queuedJobIds(RateLimiterService.RequestType.COVER_LETTER_GENERATE),
            computeDeviationQueuedJobIds(),
            computeNoFlowJobIds(jobPage.getContent()),
            computeActiveFlowJobIds(jobPage.getContent()),
            brokenFlowStepIndexByJobId.keySet(),
            brokenFlowStepIndexByJobId
        ));
    }

    public record PageData<T>(List<T> content, int number, int size, long totalElements, int totalPages) {
        public static <T> PageData<T> of(Page<T> page) {
            return new PageData<>(page.getContent(), page.getNumber(), page.getSize(),
                    page.getTotalElements(), page.getTotalPages());
        }
    }
    public record FacetOptions(List<String> locations, List<String> companies, List<String> skills, List<String> sources) {}
    public record VacanciesPageResponse(
        PageData<JobPosting> jobs,
        FacetOptions facets,
        Set<String> preferredHighlightJobIds,
        Set<String> preferredTitleJobIds,
        Set<String> appliedCompanies,
        List<String> preferredCompanyNames,
        List<String> preferredLocationNames,
        List<String> preferredSkillNames,
        List<String> excludedLocationNames,
        List<String> preferredTitleNames,
        List<String> preferredSubSourceNames,
        Map<String, Boolean> columnVisibility,
        Set<String> refreshableSources,
        Set<String> cvMatchQueuedJobIds,
        Map<String, String> cvMatchQueueTooltips,
        CvMatchService.Thresholds cvMatchThresholds,
        List<String> generatedCvJobIds,
        List<String> errorCvJobIds,
        List<String> atsWarningCvJobIds,
        List<String> needsInputCvJobIds,
        Set<String> generatingCvJobIds,
        List<String> generatedCoverLetterJobIds,
        List<String> errorCoverLetterJobIds,
        List<String> atsWarningCoverLetterJobIds,
        Set<String> generatingCoverLetterJobIds,
        Set<String> deviationQueuedJobIds,
        Set<String> noFlowJobIds,
        Set<String> activeFlowJobIds,
        Set<String> brokenFlowJobIds,
        Map<String, Integer> brokenFlowStepIndexByJobId
    ) {}
}
