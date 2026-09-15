package com.jobsearcher.android.ui.filters;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.ui.BackgroundPriorityExecutors;
import com.jobsearcher.android.ui.FilterTypeLabels;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

public class FiltersFragment extends Fragment {

    private static final List<String> FILTER_TYPES =
        Arrays.asList("companies", "locations", "titles", "skills", "sources", "actions");

    private static final int SEARCH_DEBOUNCE_MS = 300;

    // A chip row is ~32dp; on a typical phone width that's ~4-5 chips per row and ~14-16 rows
    // per screen, so 60 chips comfortably covers "about two screens" before more are needed.
    private static final int INITIAL_BATCH_SIZE = 60;
    private static final int LOAD_MORE_BATCH_SIZE = 40;

    /** One filter-type section's built views, kept around so a search only toggles chip
     *  visibility instead of tearing the whole section down (see {@link #applySearchFilter}).
     *  Chips are built lazily in batches (see {@link #loadNextBatch}) — {@code entries} is the
     *  full backing list for the type, while {@code chips}/{@code chipEntries} only cover the
     *  prefix that has actually been materialized as views so far. */
    private static class SectionViews {
        final String type;
        final View sectionView;
        final ChipGroup chipGroup;
        List<FilterEntryEntity> entries;
        final List<Chip> chips = new ArrayList<>();
        final List<FilterEntryEntity> chipEntries = new ArrayList<>();
        int loadedCount = 0;
        boolean loading = false;
        SectionViews(String type, View sectionView, ChipGroup chipGroup, List<FilterEntryEntity> entries) {
            this.type = type;
            this.sectionView = sectionView;
            this.chipGroup = chipGroup;
            this.entries = entries;
        }
    }

    private AppDatabase db;
    private LinearLayout container;
    private ScrollView scrollView;
    private List<FilterEntryEntity> allEntries = List.of();
    private String searchQuery = "";
    private ExecutorService dbExecutor;
    // Chip view construction runs here, off the UI thread, at background OS priority so
    // scrolling/typing stay smooth while filter sections (which can hold thousands of entries)
    // load in progressively — see loadNextBatch().
    private final ExecutorService lazyLoadExecutor =
        BackgroundPriorityExecutors.newSingleThread("filters-lazy-load");
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    // Keyed by filter type, insertion-ordered to match FILTER_TYPES' section order on screen.
    private final Map<String, SectionViews> sections = new LinkedHashMap<>();
    private final Handler searchDebounceHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingSearchRunnable;
    private ViewTreeObserver.OnGlobalLayoutListener globalLayoutListener;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_filters, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        db = AppDatabase.get(requireContext());
        dbExecutor = Executors.newSingleThreadExecutor();
        container = view.findViewById(R.id.filter_sections_container);
        scrollView = view.findViewById(R.id.filter_scroll_view);
        scrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> maybeLoadMoreOnScroll());
        // Layout sizes (needed by maybeLoadMoreOnScroll) aren't available synchronously right
        // after a batch of chips is attached — this catches the point where they actually settle
        // so a small section / tall screen keeps topping up until it fills or runs out.
        globalLayoutListener = this::maybeLoadMoreOnScroll;
        container.getViewTreeObserver().addOnGlobalLayoutListener(globalLayoutListener);

        FloatingActionButton fab = view.findViewById(R.id.fab_add_filter);
        fab.setOnClickListener(v -> showAddFilterDialog());

        EditText etSearch = view.findViewById(R.id.et_filter_search);
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String query = s.toString().trim().toLowerCase();
                if (pendingSearchRunnable != null) searchDebounceHandler.removeCallbacks(pendingSearchRunnable);
                pendingSearchRunnable = () -> {
                    searchQuery = query;
                    applySearchFilter();
                    // A search must be able to match entries that lazy-loading hasn't built
                    // chips for yet, so pull the rest of each section in on the same
                    // background/low-priority path instead of only the visible prefix.
                    if (!searchQuery.isEmpty()) {
                        for (SectionViews section : sections.values()) {
                            ensureFullyLoaded(section);
                        }
                    }
                };
                searchDebounceHandler.postDelayed(pendingSearchRunnable, SEARCH_DEBOUNCE_MS);
            }
        });

        db.filterEntryDao().allLive().observe(getViewLifecycleOwner(), entries -> {
            allEntries = entries != null ? entries : List.of();
            rebuildAllChips(allEntries);
        });
    }

    /**
     * Regroups every entry by filter type — expensive (this table can hold thousands of entries
     * across titles/locations/skills) — so it only runs when the underlying data actually
     * changed (a filter add/remove reaching Room), and the grouping itself happens off the UI
     * thread. The result is then diffed against what's on screen by
     * {@link #reconcileGroupedEntries}, not used to tear everything down — see that method for
     * why. Typing in the search box must NOT go through here: see {@link #applySearchFilter} for
     * that path.
     */
    private void rebuildAllChips(List<FilterEntryEntity> entries) {
        lazyLoadExecutor.execute(() -> {
            Map<String, List<FilterEntryEntity>> grouped = entries.stream()
                // pendingRemove entries linger in the table until the next sync deletes them —
                // treat them as already gone so a just-removed chip doesn't reappear on rebuild.
                .filter(e -> !e.pendingRemove)
                .collect(Collectors.groupingBy(e -> e.filterType));
            mainHandler.post(() -> {
                if (getView() == null) return;
                reconcileGroupedEntries(grouped);
            });
        });
    }

    /**
     * Diffs the latest DB snapshot against what's on screen instead of tearing every section
     * down and lazily rebuilding it — most emissions here are just the LiveData echo of a single
     * chip's own optimistic removal (see {@link #removeChipAnimated}), which has already been
     * applied locally, so this is normally a no-op. Only a genuinely new entry (e.g. added via
     * the dialog, or synced in) triggers a refresh, and it's scoped to that one section.
     */
    private void reconcileGroupedEntries(Map<String, List<FilterEntryEntity>> grouped) {
        for (String type : FILTER_TYPES) {
            List<FilterEntryEntity> newEntries = grouped.getOrDefault(type, List.of());
            SectionViews section = sections.get(type);
            if (section == null) {
                if (!newEntries.isEmpty()) addSection(type, newEntries);
                continue;
            }
            if (newEntries.isEmpty()) {
                sections.remove(type);
                container.removeView(section.sectionView);
                continue;
            }
            reconcileSection(section, newEntries);
        }
        applySearchFilter();
    }

    private static String entryKey(FilterEntryEntity e) {
        return e.filterType + " " + e.value;
    }

    private void reconcileSection(SectionViews section, List<FilterEntryEntity> newEntries) {
        Set<String> oldKeys = new HashSet<>();
        for (FilterEntryEntity e : section.entries) oldKeys.add(entryKey(e));
        boolean hasAddition = false;
        for (FilterEntryEntity e : newEntries) {
            if (!oldKeys.contains(entryKey(e))) { hasAddition = true; break; }
        }
        if (hasAddition) {
            // Not the hot "single removal" path — cheap enough to refresh just this section
            // fresh, without touching any other section already on screen.
            sections.remove(section.type);
            container.removeView(section.sectionView);
            addSection(section.type, newEntries);
            return;
        }

        Set<String> newKeys = new HashSet<>();
        for (FilterEntryEntity e : newEntries) newKeys.add(entryKey(e));
        for (int i = section.chipEntries.size() - 1; i >= 0; i--) {
            FilterEntryEntity e = section.chipEntries.get(i);
            if (!newKeys.contains(entryKey(e))) {
                Chip chip = section.chips.remove(i);
                section.chipEntries.remove(i);
                section.loadedCount--;
                removeWithReflow(section.chipGroup, chip);
            }
        }
        section.entries = new ArrayList<>(newEntries);
    }

    /** Creates a section's header/ChipGroup only; its chips are filled in by loadNextBatch. */
    private void addSection(String title, List<FilterEntryEntity> entries) {
        View sectionView = LayoutInflater.from(requireContext())
            .inflate(R.layout.item_filter_section, container, false);

        TextView tvTitle = sectionView.findViewById(R.id.tv_filter_type);
        tvTitle.setText(FilterTypeLabels.forType(requireContext(), title));

        ChipGroup chipGroup = sectionView.findViewById(R.id.chip_group);
        SectionViews sectionViews = new SectionViews(title, sectionView, chipGroup, new ArrayList<>(entries));
        sections.put(title, sectionViews);
        container.addView(sectionView);

        loadNextBatch(sectionViews, INITIAL_BATCH_SIZE);
    }

    /**
     * Builds the next {@code batchSize} chips for a section on the low-priority background
     * executor (see {@link #lazyLoadExecutor}) and attaches them on the main thread once ready.
     * This is what turns "thousands of chips" into "a couple of screens now, the rest as you
     * scroll" instead of a single blocking rebuild.
     */
    private void loadNextBatch(SectionViews section, int batchSize) {
        if (getContext() == null) return;
        if (section.loading || section.loadedCount >= section.entries.size()) return;
        section.loading = true;

        int from = section.loadedCount;
        int to = Math.min(from + batchSize, section.entries.size());
        List<FilterEntryEntity> batch = new ArrayList<>(section.entries.subList(from, to));
        // Captured on the main thread: requireContext() must not run on lazyLoadExecutor since
        // the fragment could detach while this batch is being built.
        Context ctx = requireContext();

        lazyLoadExecutor.execute(() -> {
            List<Chip> built = new ArrayList<>(batch.size());
            for (FilterEntryEntity entry : batch) {
                Chip chip = new Chip(ctx);
                chip.setText(entry.value);
                chip.setCloseIconVisible(true);
                chip.setChipBackgroundColorResource(
                    entry.preferred ? R.color.filter_include : R.color.filter_exclude);
                built.add(chip);
            }
            mainHandler.post(() -> {
                if (getView() == null) return;
                for (int i = 0; i < built.size(); i++) {
                    Chip chip = built.get(i);
                    FilterEntryEntity entry = batch.get(i);
                    chip.setOnCloseIconClickListener(
                        v -> removeChipAnimated(section, chip, entry));
                    section.chipGroup.addView(chip);
                    section.chips.add(chip);
                    section.chipEntries.add(entry);
                }
                section.loadedCount = to;
                section.loading = false;
                applySearchFilter();
                // Small sections or a tall screen may not produce a scrollable area at all —
                // top up automatically so there's always at least a bit more to reveal.
                maybeLoadMoreOnScroll();
            });
        });
    }

    /** Forces a section fully in, batch by batch, without blocking the UI thread — used when a
     *  search needs to match entries lazy-loading hasn't materialized chips for yet. */
    private void ensureFullyLoaded(SectionViews section) {
        if (section.loadedCount >= section.entries.size()) return;
        if (section.loading) {
            mainHandler.postDelayed(() -> ensureFullyLoaded(section), 16);
            return;
        }
        loadNextBatch(section, LOAD_MORE_BATCH_SIZE);
        mainHandler.postDelayed(() -> ensureFullyLoaded(section), 16);
    }

    /** Scroll-driven infinite loading: once the user is within about a screen of the bottom,
     *  load the next batch for the first section that still has more entries to show. */
    private void maybeLoadMoreOnScroll() {
        if (scrollView == null) return;
        int viewportHeight = scrollView.getHeight();
        int scrollY = scrollView.getScrollY();
        int contentHeight = container.getHeight();
        if (contentHeight - (scrollY + viewportHeight) > viewportHeight) return;

        for (SectionViews section : sections.values()) {
            if (section.loadedCount < section.entries.size()) {
                loadNextBatch(section, LOAD_MORE_BATCH_SIZE);
                return;
            }
        }
    }

    /**
     * The actual search path: toggles visibility on the already-built chips instead of
     * recreating any views, so it stays cheap regardless of how many filter entries exist.
     * A section collapses entirely once none of its chips match.
     */
    private void applySearchFilter() {
        for (SectionViews section : sections.values()) {
            boolean anyVisible = false;
            for (int i = 0; i < section.chips.size(); i++) {
                boolean matches = searchQuery.isEmpty()
                    || section.chipEntries.get(i).value.toLowerCase().contains(searchQuery);
                section.chips.get(i).setVisibility(matches ? View.VISIBLE : View.GONE);
                anyVisible |= matches;
            }
            section.sectionView.setVisibility(anyVisible ? View.VISIBLE : View.GONE);
        }
    }

    /**
     * Dissolves the tapped chip (fade + shrink) and, once it's gone, slides the remaining
     * chips into the freed space; if it was the last chip in its section, the whole section
     * collapses the same way. The DB write happens in the background alongside the animation.
     */
    private void removeChipAnimated(SectionViews section, Chip chip, FilterEntryEntity entry) {
        chip.setCloseIconVisible(false);
        chip.setEnabled(false);
        removeFilter(entry);

        // Apply the removal to this section's bookkeeping now, optimistically, so that when the
        // LiveData observer echoes this same change back (see reconcileSection), it sees nothing
        // new to do instead of re-deriving the removal a second time.
        int idx = section.chipEntries.indexOf(entry);
        if (idx >= 0) {
            section.chips.remove(idx);
            FilterEntryEntity removed = section.chipEntries.remove(idx);
            section.loadedCount--;
            section.entries.remove(removed);
        }

        chip.animate()
            .alpha(0f).scaleX(0.6f).scaleY(0.6f)
            .setDuration(180)
            .withEndAction(() -> {
                if (getView() == null) return;
                if (section.chipGroup.getChildCount() <= 1) {
                    sections.remove(section.type);
                    removeWithReflow(container, section.sectionView);
                } else {
                    removeWithReflow(section.chipGroup, chip);
                }
            })
            .start();
    }

    /**
     * FLIP-style reflow: records where the siblings currently sit, removes the target view,
     * then slides each sibling from its old position into its new one so the gap it leaves
     * behind closes smoothly instead of jumping.
     */
    private void removeWithReflow(ViewGroup parent, View target) {
        Map<View, int[]> oldPos = new HashMap<>();
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child == target) continue;
            oldPos.put(child, new int[]{child.getLeft(), child.getTop()});
        }
        parent.removeView(target);
        parent.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                parent.getViewTreeObserver().removeOnPreDrawListener(this);
                for (Map.Entry<View, int[]> e : oldPos.entrySet()) {
                    View child = e.getKey();
                    int dx = e.getValue()[0] - child.getLeft();
                    int dy = e.getValue()[1] - child.getTop();
                    if (dx != 0 || dy != 0) {
                        child.setTranslationX(dx);
                        child.setTranslationY(dy);
                        child.animate().translationX(0).translationY(0)
                            .setDuration(220)
                            .setInterpolator(new DecelerateInterpolator())
                            .start();
                    }
                }
                return true;
            }
        });
    }

    private void removeFilter(FilterEntryEntity entry) {
        dbExecutor.execute(() -> {
            if (entry.pendingAdd) {
                // Was pending add — just delete locally, no need to sync remove
                db.filterEntryDao().delete(entry.filterType, entry.value);
            } else {
                entry.pendingAdd = false;
                entry.pendingRemove = true;
                db.filterEntryDao().upsert(entry);
            }
        });
    }

    private void showAddFilterDialog() {
        String[] labels = FILTER_TYPES.stream()
            .map(t -> FilterTypeLabels.forType(requireContext(), t))
            .toArray(String[]::new);
        final int[] selectedType = {0};

        new AlertDialog.Builder(requireContext())
            .setTitle(R.string.filter_type_title)
            .setSingleChoiceItems(labels, 0, (d, which) -> selectedType[0] = which)
            .setPositiveButton(R.string.action_next, (d, which) ->
                showAddValueDialog(FILTER_TYPES.get(selectedType[0])))
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    private void showAddValueDialog(String filterType) {
        final boolean[] preferred = {false};

        View dialogView = LayoutInflater.from(requireContext())
            .inflate(R.layout.dialog_add_filter, null);
        EditText etValue = dialogView.findViewById(R.id.et_filter_value);

        new AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.add_filter_title, FilterTypeLabels.forType(requireContext(), filterType)))
            .setView(dialogView)
            .setPositiveButton(R.string.action_exclude, (d, w) -> addFilter(filterType, etValue.getText().toString().trim(), false))
            .setNeutralButton(R.string.action_include, (d, w) -> addFilter(filterType, etValue.getText().toString().trim(), true))
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    private void addFilter(String filterType, String value, boolean preferred) {
        if (value.isEmpty()) return;
        dbExecutor.execute(() -> {
            FilterEntryEntity entry = new FilterEntryEntity();
            entry.filterType = filterType;
            entry.value = value;
            entry.preferred = preferred;
            entry.addedAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            entry.pendingAdd = true;
            entry.pendingRemove = false;
            db.filterEntryDao().upsert(entry);
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (pendingSearchRunnable != null) searchDebounceHandler.removeCallbacks(pendingSearchRunnable);
        if (globalLayoutListener != null) {
            container.getViewTreeObserver().removeOnGlobalLayoutListener(globalLayoutListener);
        }
        mainHandler.removeCallbacksAndMessages(null);
        dbExecutor.shutdownNow();
        lazyLoadExecutor.shutdownNow();
    }
}
