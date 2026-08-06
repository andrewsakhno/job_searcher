package com.jobsearcher.android.ui.vacancies;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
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

import com.jobsearcher.android.MainActivity;
import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.VacancyEntity;
import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.network.SyncApiService;
import com.jobsearcher.android.network.SyncManager;
import com.jobsearcher.android.prefs.SyncPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.time.LocalDateTime;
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
    private static final String[] CV_LANGUAGES = {"English", "Polish", "Russian", "Ukrainian"};

    /**
     * Both re-created in onViewCreated and torn down in onDestroyView, so leaving this tab
     * (fragment replaced) interrupts whatever is still running instead of letting it finish
     * against a dead view. networkExecutor is single-threaded so direct webapp calls (CV pill,
     * score pill) queue up instead of racing; dbExecutor is single-threaded for the same reason
     * on local Room writes.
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
    private CheckBox cbHideAppliedDeleted;
    private TextView tvVacancyCount;
    private FrameLayout shatterOverlay;

    private List<VacancyEntity> rawVacancies = new ArrayList<>();
    private List<FilterEntryEntity> filterEntries = new ArrayList<>();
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

        RecyclerView rv = view.findViewById(R.id.rv_vacancies);
        rv.setLayoutManager(new LinearLayoutManager(requireContext()));
        rv.setAdapter(adapter);
        shatterOverlay = view.findViewById(R.id.shatter_overlay);
        attachSwipeToDismiss(rv);

        tvBanner = view.findViewById(R.id.tv_new_vacancies_banner);

        cbHideAppliedDeleted = view.findViewById(R.id.cb_hide_applied_deleted);
        tvVacancyCount = view.findViewById(R.id.tv_vacancy_count);
        cbHideAppliedDeleted.setChecked(prefs.isHideAppliedDeleted());
        cbHideAppliedDeleted.setOnCheckedChangeListener((btn, checked) -> {
            prefs.setHideAppliedDeleted(checked);
            recompute();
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
        dbExecutor.execute(() -> {
            List<VacancyEntity> vacancies = db.vacancyDao().searchOnce(keyword);
            Set<String> applied = new HashSet<>(db.vacancyDao().findAppliedCompaniesLower());
            runOnUi(() -> {
                rawVacancies = vacancies != null ? vacancies : new ArrayList<>();
                appliedCompanies = applied;
                adapter.setAppliedCompanies(appliedCompanies);
                recompute();
            });
        });
    }

    private void recompute() {
        VacancyAdapter.FilterContext ctx = VacancyAdapter.FilterContext.from(filterEntries);
        List<VacancyEntity> visible = VacancyFilter.apply(rawVacancies, ctx, cbHideAppliedDeleted.isChecked());
        adapter.setItems(visible);
        tvVacancyCount.setText(getString(R.string.vacancy_count_format, visible.size()));
    }

    /**
     * Swiping a card triggers the same dismiss flow as the card's "Dismiss" text link — dismissed
     * vacancies stay in the list (re-styled, actions row hidden) rather than being removed. The
     * `dismissed` flag is flipped on the shared VacancyEntity and recompute() runs synchronously,
     * inside onSwiped, before the async DB write: ItemTouchHelper resets the row's swipe offset
     * right after onSwiped returns, so if that reset happened before the row's filtered/restyled
     * state caught up, the card would flash back to its pre-swipe look and only then update once
     * the DB round trip finished. Only one direction is active at a time, per the user's Settings
     * choice (read live, so a settings change takes effect without restarting); already-applied/
     * dismissed cards (no visible Apply/Dismiss row) aren't swipeable.
     */
    private void attachSwipeToDismiss(RecyclerView rv) {
        ItemTouchHelper helper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(0, 0) {
            @Override
            public int getSwipeDirs(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
                int position = viewHolder.getBindingAdapterPosition();
                VacancyEntity v = position == RecyclerView.NO_POSITION ? null : adapter.getItem(position);
                if (v == null || v.appliedAt != null || Boolean.TRUE.equals(v.dismissed)) return 0;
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
     * bearing on the dismiss flow — it's fired-and-forgotten alongside it.
     */
    private void spawnShatterEffect(View itemView) {
        int w = itemView.getWidth();
        int h = itemView.getHeight();
        if (w <= 0 || h <= 0) return;
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        itemView.draw(new Canvas(bitmap));
        CardShatterView shatter = new CardShatterView(requireContext(), bitmap);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = itemView.getLeft();
        lp.topMargin = itemView.getTop();
        shatter.setLayoutParams(lp);
        shatterOverlay.addView(shatter);
        shatter.start(() -> shatterOverlay.removeView(shatter));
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
                String nowIso = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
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
        String nowIso = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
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
                byte[] bytes = db.vacancyDao().getPdfBytes(vacancy.jobId);
                if (bytes == null || bytes.length == 0) {
                    Response<okhttp3.ResponseBody> resp =
                        syncManager.apiFor(host).getGeneratedCvPdf(vacancy.jobId).execute();
                    if (resp.isSuccessful() && resp.body() != null) {
                        bytes = resp.body().bytes();
                        // Persist so the next download of this CV is fully offline.
                        db.vacancyDao().updatePdfBytes(vacancy.jobId, bytes);
                    } else {
                        toastOnUi(getString(R.string.toast_download_failed, "HTTP " + resp.code()));
                        return;
                    }
                }
                savePdfToDownloads(host, vacancy, candidateName, bytes);
            } catch (Exception e) {
                toastOnUi(getString(R.string.toast_download_failed, e.getMessage()));
            }
        });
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
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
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
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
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
        networkExecutor.shutdownNow();
        dbExecutor.shutdownNow();
    }
}
