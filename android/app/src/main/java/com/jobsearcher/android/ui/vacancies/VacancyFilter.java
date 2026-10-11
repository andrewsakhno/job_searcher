package com.jobsearcher.android.ui.vacancies;

import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;
import com.jobsearcher.android.prefs.SyncPreferences;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
                                    boolean hideAppliedDeleted, int minVectorScore) {
        VacancyAdapter.FilterContext context = VacancyAdapter.FilterContext.from(filterEntries);
        return apply(vacancies, context, hideAppliedDeleted, minVectorScore).size();
    }

    static List<VacancyEntity> apply(List<VacancyEntity> vacancies, VacancyAdapter.FilterContext f,
                                     boolean hideAppliedDeleted, int minVectorScore) {
        List<VacancyEntity> out = new ArrayList<>();
        if (vacancies == null) return out;

        List<String> actions = resolveActions(f.actionValues);
        boolean showApplied = actions.contains("apply");
        boolean showDismissed = actions.contains("delete");

        for (VacancyEntity v : vacancies) {
            if (hideAppliedDeleted && (v.appliedAt != null || Boolean.TRUE.equals(v.dismissed)
                    || Boolean.TRUE.equals(v.removedRemotely))) continue;
            if (isBelowMinVectorScore(v, minVectorScore)) continue;
            if (isExcluded(v, f, showApplied, showDismissed)) continue;
            out.add(v);
        }

        boolean anyMarked = out.stream().anyMatch(v -> Boolean.TRUE.equals(v.marked));
        boolean anyRecommended = out.stream().anyMatch(v -> Boolean.TRUE.equals(v.recommended));
        boolean hasBoost = anyMarked || anyRecommended || !f.prefCompanies.isEmpty() || !f.prefLocations.isEmpty()
                || !f.prefTitles.isEmpty() || !f.prefSkills.isEmpty() || !f.prefSubSources.isEmpty();

        // Precompute each row's sort key once (O(n)) instead of letting the Comparator re-parse
        // discoveredAt and, when boosted, re-walk the preferred-match checks on every comparison
        // the sort makes (O(n log n) calls) — this list can run through recompute() on the main
        // thread on every keystroke/filter toggle, so redundant per-comparison work is felt as jank.
        LocalDateTime now = LocalDateTime.now();
        Map<String, LocalDateTime> dateCache = new HashMap<>();
        for (VacancyEntity v : out) dateCache.put(v.jobId, parseDt(v.discoveredAt));
        Comparator<VacancyEntity> byDateDesc = Comparator.comparing(
                (VacancyEntity v) -> dateCache.get(v.jobId),
                Comparator.nullsLast(Comparator.reverseOrder()));

        if (hasBoost) {
            Map<String, Integer> blockCache = new HashMap<>();
            for (VacancyEntity v : out) blockCache.put(v.jobId, sortBlock(v, f, now));
            out.sort(Comparator.<VacancyEntity>comparingInt(v -> blockCache.get(v.jobId)).thenComparing(byDateDesc));
        } else {
            out.sort(byDateDesc);
        }
        return out;
    }

    private static boolean isExcluded(VacancyEntity v, VacancyAdapter.FilterContext f,
                                      boolean showApplied, boolean showDismissed) {
        if (isExcludedCheap(v, f, showApplied, showDismissed)) return true;

        // titles (exclude — substring, case-insensitive; see AhoCorasick for why this isn't a
        // per-pattern String.contains() loop)
        return v.title != null && !f.excTitles.isEmpty() && f.excTitleMatcher.matchesAny(v.title.toLowerCase());
    }

    /**
     * Every exclusion check except the title Aho-Corasick match — all plain O(1) set lookups.
     * Split out so {@link #applyQuick} can run the same exclusions synchronously on the main
     * thread for the immediate pre-{@link #apply} paint (see its Javadoc for why).
     */
    private static boolean isExcludedCheap(VacancyEntity v, VacancyAdapter.FilterContext f,
                                           boolean showApplied, boolean showDismissed) {
        // actions
        if (!showApplied && v.appliedAt != null) return true;
        if (!showDismissed && Boolean.TRUE.equals(v.dismissed)) return true;

        // companies (exclude — case-insensitive)
        if (v.company != null && f.excCompanies.contains(v.company.toLowerCase())) return true;

        // subSources (exclude — mirrors VacancySpecService: subSource is null for every non-FreeHire
        // row, and a null subSource must never be excluded, only a matching non-null one)
        if (v.subSource != null && f.excSubSources.contains(v.subSource.toLowerCase())) return true;

        // sources (include-only, case-insensitive)
        if (!f.includeSources.isEmpty() && (v.source == null || !f.includeSources.contains(v.source.toLowerCase()))) return true;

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
                    if (!f.excLocations.contains(loc.toLowerCase())) { allExcluded = false; break; }
                }
                if (allExcluded) return true;
            }
        }
        return false;
    }

    /**
     * Same exclusions as {@link #apply} minus the title Aho-Corasick match and the sort — for the
     * immediate main-thread paint in {@code VacanciesFragment#reloadWithKeyword}, which shows
     * {@code rawVacancies} right away rather than leaving the list empty until {@link #apply}'s
     * pass finishes on a background thread. Without this, every company/location/subSource/skill
     * exclusion (all cheap set lookups, unlike title matching) would flash into view for however
     * long that background pass takes — long enough to be mistaken for a persistent filter bug on
     * a large list, especially right after a sync.
     */
    public static List<VacancyEntity> applyQuick(List<VacancyEntity> vacancies, VacancyAdapter.FilterContext f,
                                                  boolean hideAppliedDeleted, int minVectorScore) {
        List<VacancyEntity> out = new ArrayList<>();
        if (vacancies == null) return out;
        List<String> actions = resolveActions(f.actionValues);
        boolean showApplied = actions.contains("apply");
        boolean showDismissed = actions.contains("delete");
        for (VacancyEntity v : vacancies) {
            if (hideAppliedDeleted && (v.appliedAt != null || Boolean.TRUE.equals(v.dismissed)
                    || Boolean.TRUE.equals(v.removedRemotely))) continue;
            if (isBelowMinVectorScore(v, minVectorScore)) continue;
            if (isExcludedCheap(v, f, showApplied, showDismissed)) continue;
            out.add(v);
        }
        return out;
    }

    /**
     * Mirrors the webapp's {@code VacancySpecService#minVectorScore}: {@link
     * SyncPreferences#NO_VECTOR_SCORE_MIN_FILTER} means the filter is off, and a vacancy never
     * vector-matched yet ({@code cvMatchVectorScore == null}) always passes regardless of
     * threshold, so vacancies pending scoring aren't hidden until a real score is available.
     */
    private static boolean isBelowMinVectorScore(VacancyEntity v, int minVectorScore) {
        if (minVectorScore == SyncPreferences.NO_VECTOR_SCORE_MIN_FILTER) return false;
        if (v.cvMatchVectorScore == null) return false;
        return v.cvMatchVectorScore < minVectorScore;
    }

    /** -1=active recommended, 0=marked, 1=fresh+preferred, 2=fresh, 3=preferred, 4=active, 5=applied/dismissed. */
    private static int sortBlock(VacancyEntity v, VacancyAdapter.FilterContext f, LocalDateTime now) {
        boolean active = v.appliedAt == null && !Boolean.TRUE.equals(v.dismissed)
                && !Boolean.TRUE.equals(v.removedRemotely);
        if (active && Boolean.TRUE.equals(v.recommended)) return -1;
        if (Boolean.TRUE.equals(v.marked)) return 0;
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
        if (v.company != null && f.prefCompanies.contains(v.company.toLowerCase())) return true;
        if (v.subSource != null && f.prefSubSources.contains(v.subSource.toLowerCase())) return true;
        if (!f.prefLocations.isEmpty()) {
            for (String loc : tokens(v.locations)) {
                if (f.prefLocations.contains(loc.toLowerCase())) return true;
            }
        }
        if (v.title != null && !f.prefTitles.isEmpty() && f.prefTitleMatcher.matchesAny(v.title.toLowerCase())) {
            return true;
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
