package com.jobsearcher.android.ui.vacancies;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.VacancyEntity;
import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.prefs.SyncPreferences;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

public class VacanciesFragment extends Fragment implements VacancyAdapter.ActionListener {

    private static final int PULL_TO_REFRESH_TRIGGER_DISTANCE_DP = 150;

    private VacancyAdapter adapter;
    private AppDatabase db;
    private SyncPreferences prefs;
    private EditText etSearch;
    private TextView tvBanner;
    private CheckBox cbHideAppliedDeleted;

    private List<VacancyEntity> rawVacancies = new ArrayList<>();
    private List<FilterEntryEntity> filterEntries = new ArrayList<>();

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_vacancies, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        db = AppDatabase.get(requireContext());
        prefs = new SyncPreferences(requireContext());
        adapter = new VacancyAdapter();
        adapter.setActionListener(this);

        RecyclerView rv = view.findViewById(R.id.rv_vacancies);
        rv.setLayoutManager(new LinearLayoutManager(requireContext()));
        rv.setAdapter(adapter);

        tvBanner = view.findViewById(R.id.tv_new_vacancies_banner);

        cbHideAppliedDeleted = view.findViewById(R.id.cb_hide_applied_deleted);
        cbHideAppliedDeleted.setChecked(prefs.isHideAppliedDeleted());
        cbHideAppliedDeleted.setOnCheckedChangeListener((btn, checked) -> {
            prefs.setHideAppliedDeleted(checked);
            recompute();
        });

        // Pull-down: reload from DB + hide banner — deliberately does NOT trigger a sync.
        SwipeRefreshLayout swipeRefresh = view.findViewById(R.id.swipe_refresh);
        swipeRefresh.setOnRefreshListener(() -> {
            tvBanner.setVisibility(View.GONE);
            reloadWithKeyword(etSearch.getText().toString().trim());
            swipeRefresh.setRefreshing(false);
        });
        swipeRefresh.setOnChildScrollUpCallback((parent, child) -> rv.canScrollVertically(-1));
        // Default trigger distance fires on a small accidental downward drag while scrolling the
        // list; require a longer deliberate pull before the refresh actually kicks in.
        swipeRefresh.setDistanceToTriggerSync((int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, PULL_TO_REFRESH_TRIGGER_DISTANCE_DP, getResources().getDisplayMetrics()));

        etSearch = view.findViewById(R.id.et_search);
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { reloadWithKeyword(s.toString().trim()); }
        });

        // Filter changes immediately re-filter/re-sort the current snapshot.
        db.filterEntryDao().allLive().observe(getViewLifecycleOwner(), entries -> {
            filterEntries = entries != null ? entries : new ArrayList<>();
            adapter.setFilters(filterEntries);
            recompute();
        });

        reloadWithKeyword("");
    }

    /**
     * Called by MainActivity when a sync brings in new vacancies that weren't in the DB before.
     * Shows the banner instead of auto-updating the table.
     */
    public void showNewVacanciesBanner() {
        tvBanner.setVisibility(View.VISIBLE);
    }

    private void reloadWithKeyword(String keyword) {
        Executors.newSingleThreadExecutor().execute(() -> {
            List<VacancyEntity> vacancies = db.vacancyDao().searchOnce(keyword);
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    rawVacancies = vacancies != null ? vacancies : new ArrayList<>();
                    recompute();
                });
            }
        });
    }

    private void recompute() {
        VacancyAdapter.FilterContext ctx = VacancyAdapter.FilterContext.from(filterEntries);
        adapter.setItems(VacancyFilter.apply(rawVacancies, ctx, cbHideAppliedDeleted.isChecked()));
    }

    @Override
    public void onApply(VacancyEntity vacancy) {
        String keyword = etSearch.getText().toString().trim();
        String nowIso = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        Executors.newSingleThreadExecutor().execute(() -> {
            db.vacancyDao().applyVacancy(vacancy.jobId, nowIso);
            List<VacancyEntity> updated = db.vacancyDao().searchOnce(keyword);
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    rawVacancies = updated != null ? updated : new ArrayList<>();
                    recompute();
                });
            }
        });
    }

    @Override
    public void onDismiss(VacancyEntity vacancy) {
        String keyword = etSearch.getText().toString().trim();
        Executors.newSingleThreadExecutor().execute(() -> {
            db.vacancyDao().dismissVacancy(vacancy.jobId);
            List<VacancyEntity> updated = db.vacancyDao().searchOnce(keyword);
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    rawVacancies = updated != null ? updated : new ArrayList<>();
                    recompute();
                });
            }
        });
    }

    @Override
    public void onMark(VacancyEntity vacancy, boolean marked) {
        String keyword = etSearch.getText().toString().trim();
        String nowIso = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        Executors.newSingleThreadExecutor().execute(() -> {
            db.vacancyDao().setMarked(vacancy.jobId, marked, nowIso);
            List<VacancyEntity> updated = db.vacancyDao().searchOnce(keyword);
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    rawVacancies = updated != null ? updated : new ArrayList<>();
                    recompute();
                });
            }
        });
    }
}
