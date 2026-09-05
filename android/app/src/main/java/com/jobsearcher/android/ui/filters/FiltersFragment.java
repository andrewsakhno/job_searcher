package com.jobsearcher.android.ui.filters;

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
import com.jobsearcher.android.ui.FilterTypeLabels;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

public class FiltersFragment extends Fragment {

    private static final List<String> FILTER_TYPES =
        Arrays.asList("companies", "locations", "titles", "skills", "sources", "actions");

    private static final int SEARCH_DEBOUNCE_MS = 300;

    /** One filter-type section's built views, kept around so a search only toggles chip
     *  visibility instead of tearing the whole section down (see {@link #applySearchFilter}). */
    private static class SectionViews {
        final View sectionView;
        final ChipGroup chipGroup;
        final List<Chip> chips = new ArrayList<>();
        final List<FilterEntryEntity> chipEntries = new ArrayList<>();
        SectionViews(View sectionView, ChipGroup chipGroup) {
            this.sectionView = sectionView;
            this.chipGroup = chipGroup;
        }
    }

    private AppDatabase db;
    private LinearLayout container;
    private List<FilterEntryEntity> allEntries = List.of();
    private String searchQuery = "";
    private ExecutorService dbExecutor;
    // Keyed by filter type, insertion-ordered to match FILTER_TYPES' section order on screen.
    private final Map<String, SectionViews> sections = new LinkedHashMap<>();
    private final Handler searchDebounceHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingSearchRunnable;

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
     * Builds every chip for every section from scratch — expensive (this table can hold
     * thousands of entries across titles/locations/skills), so it only runs when the underlying
     * data actually changed (a filter add/remove reaching Room). Typing in the search box must
     * NOT go through here: rebuilding ~4500 Material Chip views per keystroke is exactly what was
     * freezing the UI on this screen. See {@link #applySearchFilter} for the actual search path.
     */
    private void rebuildAllChips(List<FilterEntryEntity> entries) {
        container.removeAllViews();
        sections.clear();
        Map<String, List<FilterEntryEntity>> grouped = entries.stream()
            // pendingRemove entries linger in the table until the next sync deletes them —
            // treat them as already gone so a just-removed chip doesn't reappear on rebuild.
            .filter(e -> !e.pendingRemove)
            .collect(Collectors.groupingBy(e -> e.filterType));

        for (String type : FILTER_TYPES) {
            List<FilterEntryEntity> section = grouped.getOrDefault(type, List.of());
            if (!section.isEmpty()) {
                addSection(type, section);
            }
        }
        applySearchFilter();
    }

    private void addSection(String title, List<FilterEntryEntity> entries) {
        View sectionView = LayoutInflater.from(requireContext())
            .inflate(R.layout.item_filter_section, container, false);

        TextView tvTitle = sectionView.findViewById(R.id.tv_filter_type);
        tvTitle.setText(FilterTypeLabels.forType(requireContext(), title));

        ChipGroup chipGroup = sectionView.findViewById(R.id.chip_group);
        SectionViews sectionViews = new SectionViews(sectionView, chipGroup);
        for (FilterEntryEntity entry : entries) {
            Chip chip = new Chip(requireContext());
            chip.setText(entry.value);
            chip.setCloseIconVisible(true);
            chip.setChipBackgroundColorResource(
                entry.preferred ? R.color.filter_include : R.color.filter_exclude);

            chip.setOnCloseIconClickListener(v -> removeChipAnimated(sectionView, chipGroup, chip, entry));
            chipGroup.addView(chip);
            sectionViews.chips.add(chip);
            sectionViews.chipEntries.add(entry);
        }

        sections.put(title, sectionViews);
        container.addView(sectionView);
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
    private void removeChipAnimated(View sectionView, ChipGroup chipGroup, Chip chip, FilterEntryEntity entry) {
        chip.setCloseIconVisible(false);
        chip.setEnabled(false);
        removeFilter(entry);

        chip.animate()
            .alpha(0f).scaleX(0.6f).scaleY(0.6f)
            .setDuration(180)
            .withEndAction(() -> {
                if (getView() == null) return;
                if (chipGroup.getChildCount() <= 1) {
                    removeWithReflow(container, sectionView);
                } else {
                    removeWithReflow(chipGroup, chip);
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
        dbExecutor.shutdownNow();
    }
}
