package com.jobsearcher.android.ui.fbgroups;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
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
import com.jobsearcher.android.db.entity.FacebookGroupFilterEntity;
import com.jobsearcher.android.ui.BackgroundPriorityExecutors;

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

/**
 * Drawer screen for the "FB Groups" tab's own smart filters — a "group" type (excludes every post
 * from a given group) and a "person" type (excludes one author's posts, but only within a specific
 * group, since the same display name can post in several groups). Local-only, deliberately never
 * synced with the webapp: see {@link FacebookGroupFilterEntity}'s javadoc and
 * {@code FacebookPostsFragment#isFilteredOut} for where these get applied.
 *
 * Structurally a trimmed mirror of {@code ui.filters.FiltersFragment} (same chip section layout,
 * same lazy-batch-build-off-thread pattern per the app's List Loading Principle) rather than a
 * shared base class — the two data sources (synced {@code FilterEntryDao} vs. local-only
 * {@code FacebookGroupFilterDao}) and value shapes (single value vs. person+group pair) differ
 * enough that extracting one now would mostly be indirection.
 */
public class FacebookGroupFiltersFragment extends Fragment {

    private static final List<String> FILTER_TYPES = Arrays.asList("group", "person");

    private static final int SEARCH_DEBOUNCE_MS = 300;
    private static final int INITIAL_BATCH_SIZE = 60;
    private static final int LOAD_MORE_BATCH_SIZE = 40;

    private static class SectionViews {
        final View sectionView;
        final ChipGroup chipGroup;
        final List<FacebookGroupFilterEntity> entries;
        final List<Chip> chips = new ArrayList<>();
        final List<FacebookGroupFilterEntity> chipEntries = new ArrayList<>();
        int loadedCount = 0;
        boolean loading = false;
        SectionViews(View sectionView, ChipGroup chipGroup, List<FacebookGroupFilterEntity> entries) {
            this.sectionView = sectionView;
            this.chipGroup = chipGroup;
            this.entries = entries;
        }
    }

    private AppDatabase db;
    private LinearLayout container;
    private ScrollView scrollView;
    private List<FacebookGroupFilterEntity> allEntries = List.of();
    private String searchQuery = "";
    private ExecutorService dbExecutor;
    private final ExecutorService lazyLoadExecutor =
        BackgroundPriorityExecutors.newSingleThread("fbgroup-filters-lazy-load");
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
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
                    if (!searchQuery.isEmpty()) {
                        for (SectionViews section : sections.values()) {
                            ensureFullyLoaded(section);
                        }
                    }
                };
                searchDebounceHandler.postDelayed(pendingSearchRunnable, SEARCH_DEBOUNCE_MS);
            }
        });

        db.facebookGroupFilterDao().allLive().observe(getViewLifecycleOwner(), entries -> {
            allEntries = entries != null ? entries : List.of();
            rebuildAllChips(allEntries);
        });
    }

    private void rebuildAllChips(List<FacebookGroupFilterEntity> entries) {
        lazyLoadExecutor.execute(() -> {
            Map<String, List<FacebookGroupFilterEntity>> grouped =
                entries.stream().collect(Collectors.groupingBy(e -> e.filterType));
            mainHandler.post(() -> {
                if (getView() == null) return;
                applyGroupedEntries(grouped);
            });
        });
    }

    private void applyGroupedEntries(Map<String, List<FacebookGroupFilterEntity>> grouped) {
        container.removeAllViews();
        sections.clear();
        for (String type : FILTER_TYPES) {
            List<FacebookGroupFilterEntity> section = grouped.getOrDefault(type, List.of());
            if (!section.isEmpty()) {
                addSection(type, section);
            }
        }
        applySearchFilter();
    }

    private void addSection(String type, List<FacebookGroupFilterEntity> entries) {
        View sectionView = LayoutInflater.from(requireContext())
            .inflate(R.layout.item_filter_section, container, false);

        TextView tvTitle = sectionView.findViewById(R.id.tv_filter_type);
        tvTitle.setText(labelForType(type));

        ChipGroup chipGroup = sectionView.findViewById(R.id.chip_group);
        SectionViews sectionViews = new SectionViews(sectionView, chipGroup, entries);
        sections.put(type, sectionViews);
        container.addView(sectionView);

        loadNextBatch(sectionViews, INITIAL_BATCH_SIZE);
    }

    private void loadNextBatch(SectionViews section, int batchSize) {
        if (getContext() == null) return;
        if (section.loading || section.loadedCount >= section.entries.size()) return;
        section.loading = true;

        int from = section.loadedCount;
        int to = Math.min(from + batchSize, section.entries.size());
        List<FacebookGroupFilterEntity> batch = new ArrayList<>(section.entries.subList(from, to));
        Context ctx = requireContext();

        lazyLoadExecutor.execute(() -> {
            List<Chip> built = new ArrayList<>(batch.size());
            for (FacebookGroupFilterEntity entry : batch) {
                Chip chip = new Chip(ctx);
                chip.setText(chipLabel(entry));
                chip.setCloseIconVisible(true);
                chip.setChipBackgroundColorResource(
                    entry.preferred ? R.color.filter_include : R.color.filter_exclude);
                built.add(chip);
            }
            mainHandler.post(() -> {
                if (getView() == null) return;
                for (int i = 0; i < built.size(); i++) {
                    Chip chip = built.get(i);
                    FacebookGroupFilterEntity entry = batch.get(i);
                    chip.setOnCloseIconClickListener(
                        v -> removeChipAnimated(section.sectionView, section.chipGroup, chip, entry));
                    section.chipGroup.addView(chip);
                    section.chips.add(chip);
                    section.chipEntries.add(entry);
                }
                section.loadedCount = to;
                section.loading = false;
                applySearchFilter();
                maybeLoadMoreOnScroll();
            });
        });
    }

    private void ensureFullyLoaded(SectionViews section) {
        if (section.loadedCount >= section.entries.size()) return;
        if (section.loading) {
            mainHandler.postDelayed(() -> ensureFullyLoaded(section), 16);
            return;
        }
        loadNextBatch(section, LOAD_MORE_BATCH_SIZE);
        mainHandler.postDelayed(() -> ensureFullyLoaded(section), 16);
    }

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

    private void applySearchFilter() {
        for (SectionViews section : sections.values()) {
            boolean anyVisible = false;
            for (int i = 0; i < section.chips.size(); i++) {
                boolean matches = searchQuery.isEmpty()
                    || chipLabel(section.chipEntries.get(i)).toLowerCase().contains(searchQuery);
                section.chips.get(i).setVisibility(matches ? View.VISIBLE : View.GONE);
                anyVisible |= matches;
            }
            section.sectionView.setVisibility(anyVisible ? View.VISIBLE : View.GONE);
        }
    }

    private void removeChipAnimated(View sectionView, ChipGroup chipGroup, Chip chip, FacebookGroupFilterEntity entry) {
        chip.setCloseIconVisible(false);
        chip.setEnabled(false);
        dbExecutor.execute(() -> db.facebookGroupFilterDao().delete(entry.id));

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

    private String labelForType(String type) {
        return "person".equals(type)
            ? getString(R.string.filter_type_fbgroup_person)
            : getString(R.string.filter_type_fbgroup_group);
    }

    /** "GroupName" for a group filter, "Person → Group" for a person-in-group filter. */
    private String chipLabel(FacebookGroupFilterEntity entry) {
        if ("person".equals(entry.filterType)) {
            return getString(R.string.fbgroups_filter_person_chip_format, entry.value, entry.groupContext);
        }
        return entry.value;
    }

    private void showAddFilterDialog() {
        String[] labels = FILTER_TYPES.stream()
            .map(this::labelForType)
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
        boolean isPerson = "person".equals(filterType);

        View dialogView = LayoutInflater.from(requireContext())
            .inflate(R.layout.dialog_add_facebook_group_filter, null);
        EditText etGroup = dialogView.findViewById(R.id.et_fbfilter_group);
        EditText etPerson = dialogView.findViewById(R.id.et_fbfilter_person);
        etGroup.setHint(isPerson ? R.string.fbgroups_filter_group_context_hint : R.string.fbgroups_filter_group_hint);
        etPerson.setVisibility(isPerson ? View.VISIBLE : View.GONE);

        new AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.add_filter_title, labelForType(filterType)))
            .setView(dialogView)
            .setPositiveButton(R.string.action_exclude, (d, w) -> addFilter(
                filterType, etGroup.getText().toString().trim(), etPerson.getText().toString().trim(), false))
            .setNeutralButton(R.string.action_include, (d, w) -> addFilter(
                filterType, etGroup.getText().toString().trim(), etPerson.getText().toString().trim(), true))
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    /** {@code groupValue} is the group name always; {@code personValue} is only meaningful (and required) for "person". */
    private void addFilter(String filterType, String groupValue, String personValue, boolean preferred) {
        boolean isPerson = "person".equals(filterType);
        if (groupValue.isEmpty() || (isPerson && personValue.isEmpty())) return;

        dbExecutor.execute(() -> {
            FacebookGroupFilterEntity entry = new FacebookGroupFilterEntity();
            entry.filterType = filterType;
            entry.value = isPerson ? personValue : groupValue;
            entry.groupContext = isPerson ? groupValue : null;
            entry.preferred = preferred;
            entry.addedAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            db.facebookGroupFilterDao().upsert(entry);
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
