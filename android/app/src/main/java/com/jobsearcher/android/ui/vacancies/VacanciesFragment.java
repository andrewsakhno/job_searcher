package com.jobsearcher.android.ui.vacancies;

import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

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
import com.jobsearcher.android.network.SyncApiService;
import com.jobsearcher.android.network.SyncManager;
import com.jobsearcher.android.prefs.SyncPreferences;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import retrofit2.Response;

public class VacanciesFragment extends Fragment implements VacancyAdapter.ActionListener {

    private static final int PULL_TO_REFRESH_TRIGGER_DISTANCE_DP = 150;
    private static final String[] CV_LANGUAGES = {"English", "Polish", "Russian", "Ukrainian"};

    /** Single-threaded so direct webapp calls (CV pill, score pill) queue up instead of racing. */
    private final Executor networkExecutor = Executors.newSingleThreadExecutor();

    private VacancyAdapter adapter;
    private AppDatabase db;
    private SyncPreferences prefs;
    private SyncManager syncManager;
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
        syncManager = new SyncManager(requireContext());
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
            if (Boolean.TRUE.equals(vacancy.marked)) {
                String nowIso = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                db.vacancyDao().setMarked(vacancy.jobId, false, nowIso);
            }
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

    // --- direct webapp calls (CV pill / score pill) ---
    // These talk to the webapp's sync port straight away (LAN or Tailscale — see
    // SyncManager.resolveHost), so they work even when the phone is on a different network.

    @Override
    public void onCvPill(VacancyEntity vacancy) {
        toast("Connecting to webapp…");
        networkExecutor.execute(() -> {
            String host = syncManager.resolveHost();
            if (host == null) {
                toastOnUi("Webapp unreachable — check WiFi or the Tailscale host");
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
                    toastOnUi("Webapp error: HTTP " + resp.code());
                }
            } catch (Exception e) {
                toastOnUi("Error: " + e.getMessage());
            }
        });
    }

    @Override
    public void onRequestScore(VacancyEntity vacancy) {
        new AlertDialog.Builder(requireContext())
            .setTitle(vacancy.title)
            .setMessage("Request CV-match scoring on the webapp? The score will arrive with the next sync.")
            .setPositiveButton("Request", (d, w) -> networkExecutor.execute(() -> {
                String host = syncManager.resolveHost();
                if (host == null) {
                    toastOnUi("Webapp unreachable — check WiFi or the Tailscale host");
                    return;
                }
                try {
                    Response<Map<String, Object>> resp =
                        syncManager.apiFor(host).requestCvMatch(vacancy.jobId).execute();
                    if (resp.isSuccessful()) {
                        toastOnUi("Score requested — it will appear after the next sync");
                    } else {
                        toastOnUi("Webapp error: HTTP " + resp.code());
                    }
                } catch (Exception e) {
                    toastOnUi("Error: " + e.getMessage());
                }
            }))
            .setNegativeButton("Cancel", null)
            .show();
    }

    /** Preview of the webapp-rendered CV HTML with a "Download PDF" action (DownloadManager). */
    private void showCvPreviewDialog(String host, VacancyEntity vacancy, String candidateName) {
        if (getContext() == null) return;
        String baseUrl = syncManager.baseUrlFor(host);
        String htmlUrl = baseUrl + "cv-generate/html?jobId=" + Uri.encode(vacancy.jobId);
        String pdfUrl  = baseUrl + "cv-generate/pdf?jobId="  + Uri.encode(vacancy.jobId);

        WebView webView = new WebView(requireContext());
        webView.loadUrl(htmlUrl);

        new AlertDialog.Builder(requireContext())
            .setTitle("Generated CV")
            .setView(webView)
            .setPositiveButton("Download PDF", (d, w) -> downloadPdf(pdfUrl, vacancy, candidateName))
            .setNegativeButton("Close", null)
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

    private void downloadPdf(String pdfUrl, VacancyEntity vacancy, String candidateName) {
        try {
            String title = vacancy.title == null || vacancy.title.isEmpty() ? vacancy.jobId : vacancy.title;
            String filename = sanitizeFilename(candidateName + " - CV (" + title + ").pdf");
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(pdfUrl))
                .setMimeType("application/pdf")
                .setTitle(filename)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename);
            DownloadManager dm = (DownloadManager) requireContext().getSystemService(Context.DOWNLOAD_SERVICE);
            dm.enqueue(request);
            toast("Downloading PDF to Downloads…");
        } catch (Exception e) {
            toast("Download failed: " + e.getMessage());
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
            .setTitle("Generate tailored CV")
            .setSingleChoiceItems(CV_LANGUAGES, 0, (d, which) -> selected[0] = which)
            .setPositiveButton("Generate", (d, w) -> networkExecutor.execute(() -> {
                String language = CV_LANGUAGES[selected[0]];
                try {
                    Map<String, String> body = new HashMap<>();
                    body.put("jobId", vacancy.jobId);
                    body.put("language", language);
                    Response<Map<String, Object>> resp =
                        syncManager.apiFor(host).requestCvGenerate(body).execute();
                    if (resp.isSuccessful()) {
                        toastOnUi("CV generation requested (" + language
                            + ") — open the CV pill again in a few minutes");
                    } else {
                        toastOnUi("Generation rejected: " + errorMessage(resp));
                    }
                } catch (Exception e) {
                    toastOnUi("Error: " + e.getMessage());
                }
            }))
            .setNegativeButton("Cancel", null)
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
        if (getActivity() != null) getActivity().runOnUiThread(r);
    }

    private void toastOnUi(String message) {
        runOnUi(() -> toast(message));
    }

    private void toast(String message) {
        if (getContext() != null) Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
    }
}
