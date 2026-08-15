package com.jobsearcher.android.ui.vacancies;

import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Replicates the webapp's vacancy WHERE-filtering and preferred-boost sorting
 * ({@code VacancySpecService} + {@code VacanciesController.buildSpecWithPreferred})
 * in-memory, so the Android Vacancies tab shows the same rows in the same order as
 * the webapp. The local Room mirror is small, so an in-memory pass is cheaper and
 * simpler than reproducing the JPA Criteria subqueries in SQL.
 *
 * Per filter type (preferred flag = the {@code Include} button in the webapp modal):
 * <ul>
 *   <li><b>non-preferred</b> entry → WHERE exclusion; <b>preferred</b> entry → sort boost only.</li>
 *   <li>companies: exclude job whose company equals an excluded value.</li>
 *   <li>subSources: exclude job whose subSource equals an excluded value (no management UI on
 *       Android — entries only arrive via sync from the webapp's "Sub-sources" filter).</li>
 *   <li>locations: exclude job only if ALL its location tokens are excluded.</li>
 *   <li>titles: exclude job whose title contains an excluded value (substring, case-insensitive).</li>
 *   <li>skills: exclude job that has an excluded skill token (exact, case-insensitive).</li>
 *   <li>sources: include-only — if any source filter is present, keep only matching sources.</li>
 *   <li>actions: hide applied unless "apply" selected, hide dismissed unless "delete" selected.</li>
 * </ul>
 *
 * Sort mirrors {@code vacancies-sort.yml} (fresh-age-days=2 + the five blocks). When no
 * preferred filter exists, the webapp uses a plain {@code discoveredAt DESC}; we do the same.
 */
public final class VacancyFilter {

    /** Mirrors {@code vacancies-sort.yml} {@code sort.fresh-age-days}. */
    private static final int FRESH_AGE_DAYS = 2;

    private VacancyFilter() {}

    /**
     * How many of the given vacancies would actually be visible on the Vacancies tab under the
     * current filters — used by {@code SyncManager} so the "N new vacancies found" notification
     * reflects what the user will actually see, not the raw count of newly-synced rows.
     */
    public static int countVisible(List<VacancyEntity> vacancies, List<FilterEntryEntity> filterEntries,
                                    boolean hideAppliedDeleted) {
        VacancyAdapter.FilterContext context = VacancyAdapter.FilterContext.from(filterEntries);
        return apply(vacancies, context, hideAppliedDeleted).size();
    }

    static List<VacancyEntity> apply(List<VacancyEntity> vacancies, VacancyAdapter.FilterContext f,
                                     boolean hideAppliedDeleted) {
        List<VacancyEntity> out = new ArrayList<>();
        if (vacancies == null) return out;

        List<String> actions = resolveActions(f.actionValues);
        boolean showApplied = actions.contains("apply");
        boolean showDismissed = actions.contains("delete");

        for (VacancyEntity v : vacancies) {
            if (hideAppliedDeleted && (v.appliedAt != null || Boolean.TRUE.equals(v.dismissed))) continue;
            if (isExcluded(v, f, showApplied, showDismissed)) continue;
            out.add(v);
        }

        boolean anyMarked = out.stream().anyMatch(v -> Boolean.TRUE.equals(v.marked));
        boolean hasBoost = anyMarked || !f.prefCompanies.isEmpty() || !f.prefLocations.isEmpty()
                || !f.prefTitles.isEmpty() || !f.prefSkills.isEmpty() || !f.prefSubSources.isEmpty();

        LocalDateTime now = LocalDateTime.now();
        Comparator<VacancyEntity> byDateDesc = Comparator.comparing(
                (VacancyEntity v) -> parseDt(v.discoveredAt),
                Comparator.nullsLast(Comparator.reverseOrder()));

        if (hasBoost) {
            out.sort(Comparator.comparingInt((VacancyEntity v) -> sortBlock(v, f, now)).thenComparing(byDateDesc));
        } else {
            out.sort(byDateDesc);
        }
        return out;
    }

    private static boolean isExcluded(VacancyEntity v, VacancyAdapter.FilterContext f,
                                      boolean showApplied, boolean showDismissed) {
        // actions
        if (!showApplied && v.appliedAt != null) return true;
        if (!showDismissed && Boolean.TRUE.equals(v.dismissed)) return true;

        // companies (exclude)
        if (v.company != null && f.excCompanies.contains(v.company)) return true;

        // subSources (exclude — mirrors VacancySpecService: subSource is null for every non-FreeHire
        // row, and a null subSource must never be excluded, only a matching non-null one)
        if (v.subSource != null && f.excSubSources.contains(v.subSource)) return true;

        // sources (include-only)
        if (!f.includeSources.isEmpty() && (v.source == null || !f.includeSources.contains(v.source))) return true;

        // titles (exclude — substring, case-insensitive)
        if (v.title != null && !f.excTitles.isEmpty()) {
            String titleLower = v.title.toLowerCase();
            for (String t : f.excTitles) {
                if (!t.isEmpty() && titleLower.contains(t)) return true;
            }
        }

        // skills (exclude — exact token match, case-insensitive)
        if (!f.excSkills.isEmpty()) {
            for (String s : tokens(v.skills)) {
                if (f.excSkills.contains(s.toLowerCase())) return true;
            }
        }

        // locations (exclude only if ALL tokens excluded; jobs without locations stay visible)
        if (!f.excLocations.isEmpty()) {
            List<String> locs = tokens(v.locations);
            if (!locs.isEmpty()) {
                boolean allExcluded = true;
                for (String loc : locs) {
                    if (!f.excLocations.contains(loc)) { allExcluded = false; break; }
                }
                if (allExcluded) return true;
            }
        }
        return false;
    }

    /** 0=marked, 1=fresh+preferred, 2=fresh, 3=preferred, 4=active, 5=applied/dismissed. */
    private static int sortBlock(VacancyEntity v, VacancyAdapter.FilterContext f, LocalDateTime now) {
        if (Boolean.TRUE.equals(v.marked)) return 0;
        boolean active = v.appliedAt == null && !Boolean.TRUE.equals(v.dismissed);
        if (!active) return 5;
        LocalDateTime dt = parseDt(v.discoveredAt);
        boolean fresh = dt != null && !dt.isBefore(now.minusDays(FRESH_AGE_DAYS));
        boolean preferred = isPreferredMatch(v, f);
        if (fresh && preferred) return 1;
        if (fresh) return 2;
        if (preferred) return 3;
        return 4;
    }

    private static boolean isPreferredMatch(VacancyEntity v, VacancyAdapter.FilterContext f) {
        if (v.company != null && f.prefCompanies.contains(v.company)) return true;
        if (v.subSource != null && f.prefSubSources.contains(v.subSource)) return true;
        if (!f.prefLocations.isEmpty()) {
            for (String loc : tokens(v.locations)) {
                if (f.prefLocations.contains(loc)) return true;
            }
        }
        if (v.title != null && !f.prefTitles.isEmpty()) {
            String titleLower = v.title.toLowerCase();
            for (String t : f.prefTitles) {
                if (!t.isEmpty() && titleLower.contains(t)) return true;
            }
        }
        if (!f.prefSkills.isEmpty()) {
            for (String s : tokens(v.skills)) {
                if (f.prefSkills.contains(s.toLowerCase())) return true;
            }
        }
        return false;
    }

    /** Mirrors {@code VacancySpecService.resolveActions}. */
    private static List<String> resolveActions(List<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of("apply", "delete");
        if (raw.size() == 1 && "none".equals(raw.get(0))) return List.of();
        List<String> out = new ArrayList<>();
        for (String a : raw) {
            if (("apply".equals(a) || "delete".equals(a)) && !out.contains(a)) out.add(a);
        }
        return out;
    }

    private static List<String> tokens(String csv) {
        List<String> out = new ArrayList<>();
        if (csv == null || csv.isEmpty()) return out;
        for (String part : csv.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static LocalDateTime parseDt(String s) {
        if (s == null || s.isEmpty()) return null;
        try { return LocalDateTime.parse(s); } catch (Exception ignored) {}
        try { return LocalDate.parse(s.substring(0, 10)).atStartOfDay(); } catch (Exception ignored) {}
        return null;
    }
}
