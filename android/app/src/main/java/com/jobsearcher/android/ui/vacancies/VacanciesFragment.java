package com.jobsearcher.android.ui.vacancies;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.jobsearcher.android.MainActivity;
import com.jobsearcher.android.R;
import com.jobsearcher.android.cache.CvFileCache;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;
import com.jobsearcher.android.network.SyncApiService;
import com.jobsearcher.android.network.SyncManager;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.ui.CardShatterView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import retrofit2.Response;

public class VacanciesFragment extends Fragment implements VacancyAdapter.ActionListener {

    private static final int PULL_TO_REFRESH_TRIGGER_DISTANCE_DP = 150;
    private static final int SEARCH_DEBOUNCE_MS = 300;
    private static final int VECTOR_SCORE_MIN_SAVE_DELAY_MS = 5000;
    private static final int VECTOR_SCORE_MIN_STEP = 5;
    /** Sub-folder of the public Downloads directory that CV PDFs are saved into. */
    private static final String CV_DOWNLOAD_SUBDIR = "js";
    private static final String DEFAULT_CV_NAME = "CV";
    private static final String[] CV_LANGUAGES ={"English", "Polish", "Russian", "Ukrainian"};

    /**
     * Both re-created in onViewCreated and torn down in onDestroyView, so leaving this tab
     * (fragment replaced) interrupts whatever is still running instead of letting it finish
     * against a dead view. networkExecutor is single-threaded so direct webapp calls (CV pill,
     * score pill) queue up instead of racing; dbExecutor is single-threaded for the same reason
     * on local Room writes, and also runs recompute()'s VacancyFilter.apply() pass (see recompute()).
     */
    private ExecutorService networkExecutor;
    private ExecutorService dbExecutor;

    // On API 26-28, saving to public Downloads needs WRITE_EXTERNAL_STORAGE at runtime. If the
    // permission isn't granted yet we stash the pending download here, request it, and retry the
    // same save from the launcher callback once the user grants it (bytes are cached by then, so
    // the retry writes straight to disk without hitting the network again).
    private String pendingDownloadHost;
    private VacancyEntity pendingDownloadVacancy;
    private String pendingDownloadCandidateName;

    private final ActivityResultLauncher<String> storagePermissionLauncher =
        registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            VacancyEntity vacancy = pendingDownloadVacancy;
            String host = pendingDownloadHost;
            String candidateName = pendingDownloadCandidateName;
            pendingDownloadHost = null;
            pendingDownloadVacancy = null;
            pendingDownloadCandidateName = null;
            if (granted && vacancy != null) {
                downloadPdf(host, vacancy, candidateName);
            } else if (!granted) {
                toast(getString(R.string.toast_storage_permission_needed));
            }
        });

    private VacancyAdapter adapter;
    private AppDatabase db;
    private SyncPreferences prefs;
    private SyncManager syncManager;
    private EditText etSearch;
    private TextView tvBanner;
    private ImageView ivHideAppliedDeleted;
    private boolean hideAppliedDeleted;
    private TextView tvVacancyCount;
    private FrameLayout shatterOverlay;
    private EditText etVectorScoreMin;

    // afterTextChanged fires on every keystroke; a fast typist would otherwise hit the DB (LIKE
    // scan) plus a full recompute()/adapter diff per character. Debouncing collapses that burst
    // into a single query 300ms after the user stops typing.
    private final Handler searchDebounceHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingSearchRunnable;

    // Mirrors main.js's initVectorScoreFilter(): persisting (and re-filtering) on every keystroke
    // or +/- tap would be wasteful, so the "V >=" threshold only saves to prefs 5s after it settles.
    private final Handler vectorScoreMinDebounceHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingVectorScoreMinRunnable;

    private List<VacancyEntity> rawVacancies = new ArrayList<>();
    private List<FilterEntryEntity> filterEntries = new ArrayList<>();
    // recompute() can fire several times in a quick burst (filter LiveData batch-delivering several
    // rows, a swipe immediately followed by its own post-DB-write recompute(), etc). dbExecutor runs
    // them strictly in submission order, so a stale call would otherwise still pay the full
    // filter+sort cost only to have its result immediately overwritten by the next one. Each
    // recompute() call stamps its dbExecutor task with the current generation; the task bails out
    // early if a newer recompute() has already been requested by the time it would run or finish.
    private final java.util.concurrent.atomic.AtomicLong recomputeGeneration = new java.util.concurrent.atomic.AtomicLong();
    // Lowercased companies with at least one applied vacancy, mirrors the webapp's
    // appliedCompanies set — used to flag "you already applied to this company" on other
    // still-open rows from the same company (see VacancyAdapter's dashed company pill).
    private Set<String> appliedCompanies = new HashSet<>();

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
        syncManager = new SyncManager(requireContext());
        networkExecutor = Executors.newSingleThreadExecutor();
        dbExecutor = Executors.newSingleThreadExecutor();
        adapter = new VacancyAdapter();
        adapter.setActionListener(this);
        adapter.setScoreThresholds(prefs.getCvMatchThresholdGreen(), prefs.getCvMatchThresholdYellowLow(),
                prefs.getCvMatchThresholdYellowHigh());

        RecyclerView rv = view.findViewById(R.id.rv_vacancies);
        rv.setLayoutManager(new LinearLayoutManager(requireContext()));
        rv.setAdapter(adapter);
        shatterOverlay = view.findViewById(R.id.shatter_overlay);
        attachSwipeToDismiss(rv);

        FloatingActionButton fabScrollTop = view.findViewById(R.id.fab_scroll_top);
        fabScrollTop.setOnClickListener(v -> {
            // A full smoothScroll from deep in a long list crawls item-by-item and feels laggy;
            // jump close instantly first, then smooth-scroll the last stretch for a polished finish.
            if (((LinearLayoutManager) rv.getLayoutManager()).findFirstVisibleItemPosition() > 30) {
                rv.scrollToPosition(30);
            }
            rv.smoothScrollToPosition(0);
        });
        // Keep the FAB laid out permanently and fade it via alpha: toggling GONE/VISIBLE (or Material
        // show()/hide()) left it measured at 0x0 after a pull-to-refresh sync.
        fabScrollTop.setAlpha(0f);
        fabScrollTop.setClickable(false);
        Runnable updateFabVisibility = () -> {
                boolean show = rv.canScrollVertically(-1);
                if (show == fabScrollTop.isClickable()) return;
                fabScrollTop.setClickable(show);
                fabScrollTop.animate().alpha(show ? 1f : 0f).setDuration(150).start();
        };
        rv.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                updateFabVisibility.run();
            }
        });
        // The async DiffUtil list swap (after a sync/refresh) can change scrollability without any
        // scroll event; re-evaluate after every completed layout pass (post-from-observer ran before
        // layout and saw stale offsets).
        rv.getViewTreeObserver().addOnGlobalLayoutListener(updateFabVisibility::run);

        tvBanner = view.findViewById(R.id.tv_new_vacancies_banner);

        ivHideAppliedDeleted = view.findViewById(R.id.iv_hide_applied_deleted);
        tvVacancyCount = view.findViewById(R.id.tv_vacancy_count);
        hideAppliedDeleted = prefs.isHideAppliedDeleted();
        updateHideAppliedDeletedIcon();
        ivHideAppliedDeleted.setOnClickListener(v -> {
            hideAppliedDeleted = !hideAppliedDeleted;
            updateHideAppliedDeletedIcon();
            prefs.setHideAppliedDeleted(hideAppliedDeleted);
            recompute();
        });

        etVectorScoreMin = view.findViewById(R.id.et_vector_score_min);
        int savedMinVectorScore = prefs.getVectorScoreMinFilter();
        if (savedMinVectorScore != SyncPreferences.NO_VECTOR_SCORE_MIN_FILTER) {
            etVectorScoreMin.setText(String.valueOf(savedMinVectorScore));
        }
        view.findViewById(R.id.btn_vector_score_min_minus).setOnClickListener(b -> stepVectorScoreMin(-VECTOR_SCORE_MIN_STEP));
        view.findViewById(R.id.btn_vector_score_min_plus).setOnClickListener(b -> stepVectorScoreMin(VECTOR_SCORE_MIN_STEP));
        etVectorScoreMin.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { scheduleVectorScoreMinSave(); }
        });

        // Pull-down: run a real sync against the webapp, then reload from DB + hide banner.
        // The spinner stays up for the whole round-trip so it doubles as sync progress feedback.
        SwipeRefreshLayout swipeRefresh = view.findViewById(R.id.swipe_refresh);
        swipeRefresh.setOnRefreshListener(() -> {
            tvBanner.setVisibility(View.GONE);
            Runnable finishRefresh = () -> {
                reloadWithKeyword(etSearch.getText().toString().trim());
                swipeRefresh.setRefreshing(false);
            };
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).requestSync(finishRefresh);
            } else {
                finishRefresh.run();
            }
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
            @Override
            public void afterTextChanged(Editable s) {
                String keyword = s.toString().trim();
                if (pendingSearchRunnable != null) searchDebounceHandler.removeCallbacks(pendingSearchRunnable);
                pendingSearchRunnable = () -> reloadWithKeyword(keyword);
                searchDebounceHandler.postDelayed(pendingSearchRunnable, SEARCH_DEBOUNCE_MS);
            }
        });

        // Filter changes immediately re-filter/re-sort the current snapshot.
        db.filterEntryDao().allLive().observe(getViewLifecycleOwner(), entries -> {
            filterEntries = entries != null ? entries : new ArrayList<>();
            adapter.setFilters(filterEntries);
            recompute();
        });

        reloadWithKeyword("");
    }

    private void stepVectorScoreMin(int delta) {
        Integer current = parseVectorScoreMin(etVectorScoreMin.getText().toString());
        int base = current != null ? current : 0;
        int next = Math.max(0, Math.min(100, base + delta));
        etVectorScoreMin.setText(String.valueOf(next));
        etVectorScoreMin.setSelection(etVectorScoreMin.getText().length());
    }

    private void scheduleVectorScoreMinSave() {
        if (pendingVectorScoreMinRunnable != null) vectorScoreMinDebounceHandler.removeCallbacks(pendingVectorScoreMinRunnable);
        pendingVectorScoreMinRunnable = () -> {
            Integer parsed = parseVectorScoreMin(etVectorScoreMin.getText().toString());
            prefs.setVectorScoreMinFilter(parsed != null ? parsed : SyncPreferences.NO_VECTOR_SCORE_MIN_FILTER);
            recompute();
        };
        vectorScoreMinDebounceHandler.postDelayed(pendingVectorScoreMinRunnable, VECTOR_SCORE_MIN_SAVE_DELAY_MS);
    }

    private static Integer parseVectorScoreMin(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try { return Integer.parseInt(raw.trim()); } catch (NumberFormatException e) { return null; }
    }

    /**
     * Called by MainActivity when a sync brings in new vacancies that weren't in the DB before.
     * Shows the banner instead of auto-updating the table.
     */
    public void showNewVacanciesBanner() {
        tvBanner.setVisibility(View.VISIBLE);
    }

    private void reloadWithKeyword(String keyword) {
        // requestSync(Runnable)'s pull-to-refresh callback runs on a raw background Thread +
        // runOnUiThread with no fragment-lifecycle awareness — if the view (and dbExecutor, torn
        // down in onDestroyView) was already destroyed by the time the sync finishes, submitting
        // here would hit a RejectedExecutionException instead of a no-op.
        if (getView() == null) return;
        dbExecutor.execute(() -> {
            List<VacancyEntity> vacancies = db.vacancyDao().searchOnce(keyword);
            Set<String> applied = new HashSet<>(db.vacancyDao().findAppliedCompaniesLower());
            VacancyAdapter.FilterContext quickCtx = VacancyAdapter.FilterContext.from(filterEntries);
            runOnUi(() -> {
                rawVacancies = vacancies != null ? vacancies : new ArrayList<>();
                appliedCompanies = applied;
                adapter.setAppliedCompanies(appliedCompanies);
                // Thresholds may have just changed via a sync's /llm-config mirror; cheap no-op
                // rebind check inside setScoreThresholds if they didn't.
                adapter.setScoreThresholds(prefs.getCvMatchThresholdGreen(), prefs.getCvMatchThresholdYellowLow(),
                        prefs.getCvMatchThresholdYellowHigh());
                // Paint the just-loaded local rows immediately (already sorted by discoveredAt DESC
                // from the query) instead of leaving the list empty until recompute()'s heavier
                // Aho-Corasick title-match+sort pass finishes on dbExecutor — recompute() below
                // replaces this with the properly filtered/sorted view a moment later.
                // VacancyFilter.applyQuick() applies every OTHER exclusion (hide applied/deleted,
                // company/location/subSource/skills — all cheap set lookups, unlike title matching)
                // so those don't flash into view for however long recompute() takes on a large list.
                adapter.setItems(VacancyFilter.applyQuick(rawVacancies, quickCtx, hideAppliedDeleted, prefs.getVectorScoreMinFilter()));
                recompute();
            });
        });
    }

    /**
     * VacancyFilter.apply() is O(vacancies * title length) for title matching (see AhoCorasick) plus
     * O(vacancies) for the rest — with the list in the tens of thousands, running it synchronously
     * here regularly blocked the main thread for 5+ seconds and produced input-dispatch ANRs.
     * Snapshot the inputs and run the actual filtering on dbExecutor instead; only the resulting list
     * assignment touches the UI thread. See recomputeGeneration for why a stale queued call bails out
     * early instead of always running to completion.
     */
    private void updateHideAppliedDeletedIcon() {
        int attr = hideAppliedDeleted ? android.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorOnSurfaceVariant;
        ivHideAppliedDeleted.setColorFilter(MaterialColors.getColor(ivHideAppliedDeleted, attr));
        ivHideAppliedDeleted.setAlpha(hideAppliedDeleted ? 1f : 0.55f);
    }

    private void recompute() {
        List<VacancyEntity> vacanciesSnapshot = rawVacancies;
        List<FilterEntryEntity> filterSnapshot = filterEntries;
        boolean hideAppliedDeleted = this.hideAppliedDeleted;
        int minVectorScore = prefs.getVectorScoreMinFilter();
        long myGeneration = recomputeGeneration.incrementAndGet();
        dbExecutor.execute(() -> {
            if (recomputeGeneration.get() != myGeneration) return;
            VacancyAdapter.FilterContext ctx = VacancyAdapter.FilterContext.from(filterSnapshot);
            List<VacancyEntity> visible = VacancyFilter.apply(vacanciesSnapshot, ctx, hideAppliedDeleted, minVectorScore);
            if (recomputeGeneration.get() != myGeneration) return;
            runOnUi(() -> {
                adapter.setItems(visible);
                tvVacancyCount.setText(getString(R.string.vacancy_count_format, visible.size()));
            });
        });
    }

    /**
     * Swiping a card triggers the same dismiss flow as the card's "Dismiss" text link — dismissed
     * vacancies stay in the list (re-styled, actions row hidden) rather than being removed. The
     * `dismissed` flag is flipped on the shared VacancyEntity and the row is rebound synchronously,
     * inside onSwiped, before the async DB write: ItemTouchHelper resets the row's swipe offset
     * right after onSwiped returns, so if that reset happened before the row's restyled state caught
     * up, the card would flash back to its pre-swipe look and only then update once the DB round trip
     * finished. A single-row notifyItemChanged (not the full recompute(), which now runs off-thread
     * and is too slow to finish before onSwiped returns against a large list) gives that instant
     * restyle; recompute() still follows right after to fix filtering/sort order (e.g. drop the row
     * entirely when "hide applied/deleted" is on). Only one direction is active at a time, per the
     * user's Settings choice (read live, so a settings change takes effect without restarting);
     * already-applied/dismissed cards (no visible Apply/Dismiss row) aren't swipeable.
     */
    private void attachSwipeToDismiss(RecyclerView rv) {
        ItemTouchHelper helper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(0, 0) {
            @Override
            public int getSwipeDirs(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
                int position = viewHolder.getBindingAdapterPosition();
                VacancyEntity v = position == RecyclerView.NO_POSITION ? null : adapter.getItem(position);
                if (v == null || v.appliedAt != null || Boolean.TRUE.equals(v.dismissed)
                        || Boolean.TRUE.equals(v.removedRemotely)) return 0;
                return "RIGHT".equals(prefs.getDismissSwipeDirection()) ? ItemTouchHelper.RIGHT : ItemTouchHelper.LEFT;
            }

            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder,
                                   @NonNull RecyclerView.ViewHolder target) {
                return false;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
                int position = viewHolder.getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION) return;
                VacancyEntity v = adapter.getItem(position);
                if (v == null) return;
                spawnShatterEffect(viewHolder.itemView);
                v.dismissed = true;
                adapter.notifyItemChanged(position);
                recompute();
                onDismiss(v);
            }
        });
        helper.attachToRecyclerView(rv);
    }

    /**
     * Purely decorative: captures the swiped card's last on-screen appearance (undoing
     * ItemTouchHelper's swipe translation, since View.draw() ignores a view's own transform) and
     * plays it as a one-shot "shattering" overlay positioned over the row's vacated spot. No
     * bearing on the dismiss flow — it's fired-and-forgotten alongside it. See
     * {@link CardShatterView#spawnOver} (shared with FacebookPostsFragment's delete/hide pills).
     */
    private void spawnShatterEffect(View itemView) {
        CardShatterView.spawnOver(requireContext(), shatterOverlay, itemView);
    }

    @Override
    public void onApply(VacancyEntity vacancy) {
        String keyword = etSearch.getText().toString().trim();
        String nowIso = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        dbExecutor.execute(() -> {
            db.vacancyDao().applyVacancy(vacancy.jobId, nowIso);
            List<VacancyEntity> updated = db.vacancyDao().searchOnce(keyword);
            Set<String> applied = new HashSet<>(db.vacancyDao().findAppliedCompaniesLower());
            runOnUi(() -> {
                rawVacancies = updated != null ? updated : new ArrayList<>();
                appliedCompanies = applied;
                adapter.setAppliedCompanies(appliedCompanies);
                recompute();
            });
        });
    }

    @Override
    public void onDismiss(VacancyEntity vacancy) {
        String keyword = etSearch.getText().toString().trim();
        dbExecutor.execute(() -> {
            db.vacancyDao().dismissVacancy(vacancy.jobId);
            if (Boolean.TRUE.equals(vacancy.marked)) {
                // UTC, not the device zone: the webapp's "newer wins" merge for `marked`
                // (SyncService#applyMarkedChanges) compares this against its own UTC-based
                // LocalDateTime.now() as a naive value with no zone info, so a device-local
                // timestamp here would carry a permanent offset equal to the phone's UTC delta.
                String nowIso = LocalDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                db.vacancyDao().setMarked(vacancy.jobId, false, nowIso);
            }
            List<VacancyEntity> updated = db.vacancyDao().searchOnce(keyword);
            runOnUi(() -> {
                rawVacancies = updated != null ? updated : new ArrayList<>();
                recompute();
            });
        });
    }

    @Override
    public void onMark(VacancyEntity vacancy, boolean marked) {
        String keyword = etSearch.getText().toString().trim();
        // UTC — see onDismiss's setMarked(false) call for why this must match the server's clock.
        String nowIso = LocalDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        dbExecutor.execute(() -> {
            db.vacancyDao().setMarked(vacancy.jobId, marked, nowIso);
            List<VacancyEntity> updated = db.vacancyDao().searchOnce(keyword);
            runOnUi(() -> {
                rawVacancies = updated != null ? updated : new ArrayList<>();
                recompute();
            });
        });
    }

    @Override
    public void onClearRecommended(VacancyEntity vacancy) {
        String keyword = etSearch.getText().toString().trim();
        dbExecutor.execute(() -> {
            db.vacancyDao().clearRecommended(vacancy.jobId);
            List<VacancyEntity> updated = db.vacancyDao().searchOnce(keyword);
            runOnUi(() -> {
                rawVacancies = updated != null ? updated : new ArrayList<>();
                recompute();
            });
        });
    }

    @Override
    public void onReload(VacancyEntity vacancy) {
        String keyword = etSearch.getText().toString().trim();
        networkExecutor.execute(() -> {
            String host = syncManager.resolveHost();
            if (host == null) {
                toastOnUi(getString(R.string.toast_webapp_unreachable));
                return;
            }
            SyncManager.ReloadResult result = syncManager.reloadVacancy(host, vacancy.jobId);
            switch (result) {
                case OK:
                    List<VacancyEntity> updated = db.vacancyDao().searchOnce(keyword);
                    runOnUi(() -> {
                        rawVacancies = updated != null ? updated : new ArrayList<>();
                        recompute();
                    });
                    toastOnUi(getString(R.string.toast_vacancy_reloaded));
                    break;
                case NOT_FOUND:
                    toastOnUi(getString(R.string.toast_vacancy_not_found));
                    break;
                default:
                    toastOnUi(getString(R.string.toast_reload_failed));
            }
        });
    }

    // --- direct webapp calls (CV pill / score pill) ---
    // These talk to the webapp's sync port straight away (LAN or Tailscale — see
    // SyncManager.resolveHost), so they work even when the phone is on a different network.

    @Override
    public void onCvPill(VacancyEntity vacancy) {
        toast(getString(R.string.toast_connecting_webapp));
        networkExecutor.execute(() -> {
            String host = syncManager.resolveHost();
            if (host == null) {
                toastOnUi(getString(R.string.toast_webapp_unreachable));
                return;
            }
            try {
                Response<Map<String, Object>> resp =
                    syncManager.apiFor(host).getGeneratedCv(vacancy.jobId).execute();
                if (resp.isSuccessful()) {
                    String candidateName = extractCandidateName(resp.body());
                    runOnUi(() -> showCvPreviewDialog(host, vacancy, candidateName));
                } else if (resp.code() == 404) {
                    runOnUi(() -> showGenerateCvDialog(host, vacancy));
                } else {
                    toastOnUi(getString(R.string.toast_webapp_error_code, resp.code()));
                }
            } catch (Exception e) {
                toastOnUi(getString(R.string.toast_error_generic, e.getMessage()));
            }
        });
    }

    @Override
    public void onRequestScore(VacancyEntity vacancy) {
        new AlertDialog.Builder(requireContext())
            .setTitle(vacancy.title)
            .setMessage(R.string.cv_match_request_message)
            .setPositiveButton(R.string.action_request, (d, w) -> networkExecutor.execute(() -> {
                String host = syncManager.resolveHost();
                if (host == null) {
                    toastOnUi(getString(R.string.toast_webapp_unreachable));
                    return;
                }
                try {
                    Response<Map<String, Object>> resp =
                        syncManager.apiFor(host).requestCvMatch(vacancy.jobId).execute();
                    if (resp.isSuccessful()) {
                        runOnUi(() -> adapter.markScoreRequested(vacancy.jobId));
                        toastOnUi(getString(R.string.toast_score_requested));
                    } else {
                        toastOnUi(getString(R.string.toast_webapp_error_code, resp.code()));
                    }
                } catch (Exception e) {
                    toastOnUi(getString(R.string.toast_error_generic, e.getMessage()));
                }
            }))
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    @Override
    public void onRequestVectorMatch(VacancyEntity vacancy) {
        new AlertDialog.Builder(requireContext())
            .setTitle(vacancy.title)
            .setMessage(R.string.vector_match_request_message)
            .setPositiveButton(R.string.action_request, (d, w) -> networkExecutor.execute(() -> {
                String host = syncManager.resolveHost();
                if (host == null) {
                    toastOnUi(getString(R.string.toast_webapp_unreachable));
                    return;
                }
                try {
                    Response<Map<String, Object>> resp =
                        syncManager.apiFor(host).requestVectorMatch(vacancy.jobId).execute();
                    if (resp.isSuccessful()) {
                        runOnUi(() -> adapter.markVectorScoreRequested(vacancy.jobId));
                        toastOnUi(getString(R.string.toast_score_requested));
                    } else {
                        toastOnUi(getString(R.string.toast_webapp_error_code, resp.code()));
                    }
                } catch (Exception e) {
                    toastOnUi(getString(R.string.toast_error_generic, e.getMessage()));
                }
            }))
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    /** Preview of the webapp-rendered CV HTML with a "Download PDF" action. */
    private void showCvPreviewDialog(String host, VacancyEntity vacancy, String candidateName) {
        if (getContext() == null) return;
        String baseUrl = syncManager.baseUrlFor(host);
        String htmlUrl = baseUrl + "cv-generate/html?jobId=" + Uri.encode(vacancy.jobId);

        WebView webView = new WebView(requireContext());
        webView.loadUrl(htmlUrl);

        new AlertDialog.Builder(requireContext())
            .setTitle(R.string.generated_cv_title)
            .setView(webView)
            .setPositiveButton(R.string.action_download_pdf, (d, w) -> downloadPdf(host, vacancy, candidateName))
            .setNegativeButton(R.string.action_close, null)
            .show();
    }

    /** Pulls the candidate's name out of the generated CV's stored {@code contentJson} (see CvDocument), for the download filename. */
    private String extractCandidateName(Map<String, Object> generatedCvMeta) {
        try {
            Object contentJson = generatedCvMeta == null ? null : generatedCvMeta.get("contentJson");
            if (contentJson == null) return "CV";
            String name = new org.json.JSONObject((String) contentJson).optString("name", "");
            return name.isBlank() ? "CV" : name;
        } catch (Exception e) {
            return "CV";
        }
    }

    /**
     * Fetches the generated CV's PDF bytes (cache-first, then the webapp) and writes them to the
     * public Downloads folder ourselves. We can't hand the URL to the system DownloadManager: it
     * runs in a separate process that ignores this app's usesCleartextTraffic flag, so the plain
     * http:// sync URL fails there — whereas our own OkHttp stack (used here) honours it.
     */
    private void downloadPdf(String host, VacancyEntity vacancy, String candidateName) {
        networkExecutor.execute(() -> {
            try {
                byte[] bytes;
                String name = candidateName;
                // Cache-first: sync keeps the PDFs in the app's file cache, so this is usually offline.
                CvFileCache.Entry cached = new CvFileCache(requireContext()).find(vacancy.jobId);
                if (cached != null) {
                    bytes = Files.readAllBytes(cached.file.toPath());
                    name = cached.candidateName;
                } else {
                    String resolvedHost = host != null ? host : syncManager.resolveHost();
                    if (resolvedHost == null) {
                        toastOnUi(getString(R.string.toast_webapp_unreachable));
                        return;
                    }
                    Response<okhttp3.ResponseBody> resp =
                        syncManager.apiFor(resolvedHost).getGeneratedCvPdf(vacancy.jobId).execute();
                    if (!resp.isSuccessful() || resp.body() == null) {
                        toastOnUi(getString(R.string.toast_download_failed, "HTTP " + resp.code()));
                        return;
                    }
                    bytes = resp.body().bytes();
                }
                savePdfToDownloads(host, vacancy, name, bytes);
            } catch (Exception e) {
                toastOnUi(getString(R.string.toast_download_failed, e.getMessage()));
            }
        });
    }

    @Override
    public void onDownloadCv(VacancyEntity vacancy) {
        downloadPdf(null, vacancy, DEFAULT_CV_NAME);
    }

    /**
     * Writes the PDF bytes to the public Downloads folder. On API 29+ this goes through MediaStore
     * (scoped storage, no permission). On API 26-28 it needs WRITE_EXTERNAL_STORAGE — if that isn't
     * granted yet we stash the request and ask for it, retrying from the launcher callback.
     */
    private void savePdfToDownloads(String host, VacancyEntity vacancy, String candidateName, byte[] bytes) {
        String title = vacancy.title == null || vacancy.title.isEmpty() ? vacancy.jobId : vacancy.title;
        String filename = sanitizeFilename(candidateName + " - CV (" + title + ").pdf");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver resolver = requireContext().getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
                values.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + CV_DOWNLOAD_SUBDIR);
                Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    toastOnUi(getString(R.string.toast_download_failed, "MediaStore insert failed"));
                    return;
                }
                try (OutputStream out = resolver.openOutputStream(uri)) {
                    out.write(bytes);
                }
            } else {
                if (ContextCompat.checkSelfPermission(requireContext(),
                        Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    pendingDownloadHost = host;
                    pendingDownloadVacancy = vacancy;
                    pendingDownloadCandidateName = candidateName;
                    runOnUi(() -> storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE));
                    return;
                }
                File dir = new File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), CV_DOWNLOAD_SUBDIR);
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    toastOnUi(getString(R.string.toast_download_failed, "Cannot create " + dir));
                    return;
                }
                File file = new File(dir, filename);
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(bytes);
                }
            }
            toastOnUi(getString(R.string.toast_pdf_saved));
        } catch (Exception e) {
            toastOnUi(getString(R.string.toast_download_failed, e.getMessage()));
        }
    }

    /** Strips characters invalid in a filename (vacancy titles can contain slashes, colons, etc). */
    private String sanitizeFilename(String s) {
        return s.replaceAll("[\\\\/:*?\"<>|]", " ").replaceAll("\\s+", " ").trim();
    }

    /** No CV yet — pick a language and enqueue generation on the webapp. */
    private void showGenerateCvDialog(String host, VacancyEntity vacancy) {
        if (getContext() == null) return;
        final int[] selected = {0};
        new AlertDialog.Builder(requireContext())
            .setTitle(R.string.generate_cv_title)
            .setSingleChoiceItems(CV_LANGUAGES, 0, (d, which) -> selected[0] = which)
            .setPositiveButton(R.string.action_generate, (d, w) -> networkExecutor.execute(() -> {
                String language = CV_LANGUAGES[selected[0]];
                try {
                    Map<String, String> body = new HashMap<>();
                    body.put("jobId", vacancy.jobId);
                    body.put("language", language);
                    Response<Map<String, Object>> resp =
                        syncManager.apiFor(host).requestCvGenerate(body).execute();
                    if (resp.isSuccessful()) {
                        toastOnUi(getString(R.string.toast_cv_generation_requested, language));
                    } else {
                        toastOnUi(getString(R.string.toast_generation_rejected, errorMessage(resp)));
                    }
                } catch (Exception e) {
                    toastOnUi(getString(R.string.toast_error_generic, e.getMessage()));
                }
            }))
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    /** The webapp's 4xx responses carry a JSON {"error": ...} body — show it instead of just the code. */
    private static String errorMessage(Response<?> resp) {
        try {
            String body = resp.errorBody() != null ? resp.errorBody().string() : null;
            if (body != null && !body.isEmpty()) return body;
        } catch (Exception ignored) {}
        return "HTTP " + resp.code();
    }

    private void runOnUi(Runnable r) {
        if (!isAdded()) return;
        requireActivity().runOnUiThread(() -> {
            if (isAdded()) r.run();
        });
    }

    private void toastOnUi(String message) {
        runOnUi(() -> toast(message));
    }

    private void toast(String message) {
        if (getContext() != null) Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (pendingSearchRunnable != null) searchDebounceHandler.removeCallbacks(pendingSearchRunnable);
        if (pendingVectorScoreMinRunnable != null) vectorScoreMinDebounceHandler.removeCallbacks(pendingVectorScoreMinRunnable);
        networkExecutor.shutdownNow();
        dbExecutor.shutdownNow();
    }
}
