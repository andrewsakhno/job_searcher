package com.jobsearcher.android.ui.applications;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.EmailMatchEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Отклики" tab — every applied vacancy with a status badge derived from its latest Gmail-reply
 * match. Observes both the applied-vacancies list and the full email-matches table; on either
 * changing, recomputes an in-memory "jobId → latest match" reduce (max by receivedAt), mirroring
 * the backend's JobApplicationEmailMatchManager.latestByJobId. Read-only, refreshes on the normal
 * sync cadence (like Notes/Filters).
 */
public class ApplicationsFragment extends Fragment implements ApplicationAdapter.ApplicationListener {

    private ApplicationAdapter adapter;
    private AppDatabase db;
    private ExecutorService dbExecutor;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_applications, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        db = AppDatabase.get(requireContext());
        dbExecutor = Executors.newSingleThreadExecutor();

        adapter = new ApplicationAdapter();
        adapter.setListener(this);

        RecyclerView rv = view.findViewById(R.id.rv_applications);
        rv.setLayoutManager(new LinearLayoutManager(requireContext()));
        rv.setAdapter(adapter);

        db.vacancyDao().findAppliedLive().observe(getViewLifecycleOwner(),
            applied -> adapter.setItems(applied));

        db.emailMatchDao().allLive().observe(getViewLifecycleOwner(),
            matches -> adapter.setLatestByJobId(computeLatestByJobId(matches)));
    }

    /**
     * Reduces every match down to the single most-recent one per jobId (max by receivedAt, ISO
     * strings compare lexicographically). A jobId's latest match may carry a null classification —
     * that's intentional and renders as the "no reply yet" placeholder in the adapter.
     */
    private static Map<String, EmailMatchEntity> computeLatestByJobId(List<EmailMatchEntity> matches) {
        Map<String, EmailMatchEntity> latest = new HashMap<>();
        if (matches == null) return latest;
        for (EmailMatchEntity m : matches) {
            if (m.jobId == null) continue;
            EmailMatchEntity current = latest.get(m.jobId);
            if (current == null || compareReceivedAt(m.receivedAt, current.receivedAt) > 0) {
                latest.put(m.jobId, m);
            }
        }
        return latest;
    }

    private static int compareReceivedAt(String a, String b) {
        if (a == null && b == null) return 0;
        if (a == null) return -1;
        if (b == null) return 1;
        return a.compareTo(b);
    }

    @Override
    public void onRowTap(VacancyEntity vacancy) {
        final String jobId = vacancy.jobId;
        final String title = vacancy.title;
        dbExecutor.execute(() -> {
            List<EmailMatchEntity> history = db.emailMatchDao().findByJobId(jobId);
            if (!isAdded()) return;
            requireActivity().runOnUiThread(() -> showHistoryDialog(title, history));
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        dbExecutor.shutdownNow();
    }

    private void showHistoryDialog(String title, List<EmailMatchEntity> history) {
        if (!isAdded()) return;
        String message;
        if (history == null || history.isEmpty()) {
            message = getString(R.string.app_history_empty);
        } else {
            StringBuilder sb = new StringBuilder();
            for (EmailMatchEntity m : history) {
                if (sb.length() > 0) sb.append("\n\n");
                if (m.subject != null && !m.subject.isEmpty()) sb.append(m.subject).append("\n");
                if (m.senderEmail != null && !m.senderEmail.isEmpty()) sb.append(m.senderEmail).append("\n");
                sb.append(formatDateTime(m.receivedAt));
                sb.append("  [").append(classificationLabel(m.classification)).append("]");
                if (m.snippet != null && !m.snippet.isEmpty()) sb.append("\n").append(m.snippet);
            }
            message = sb.toString();
        }

        new android.app.AlertDialog.Builder(requireContext())
            .setTitle(title != null && !title.isEmpty() ? title : getString(R.string.app_history_title))
            .setMessage(message)
            .setPositiveButton(R.string.action_close, null)
            .show();
    }

    private String classificationLabel(String classification) {
        if ("INTERVIEW".equals(classification)) return getString(R.string.app_status_interview);
        if ("REJECTION".equals(classification)) return getString(R.string.app_status_rejection);
        if ("OTHER".equals(classification)) return getString(R.string.app_status_other);
        return getString(R.string.app_status_none);
    }

    /** ISO {@code LocalDateTime.toString()} → "yyyy-MM-dd HH:mm"; falls back to the raw string. */
    private static String formatDateTime(String iso) {
        if (iso == null) return "";
        try {
            if (iso.length() >= 16) return iso.substring(0, 16).replace('T', ' ');
            return iso;
        } catch (Exception e) {
            return iso;
        }
    }
}
