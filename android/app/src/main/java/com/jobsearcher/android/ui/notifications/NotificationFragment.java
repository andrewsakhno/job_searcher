package com.jobsearcher.android.ui.notifications;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.LinkedinReadyDraftEntity;
import com.jobsearcher.android.network.SyncManager;
import com.jobsearcher.android.network.SyncApiService;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Notification" tab (opened from the drawer, or automatically from an FCM push tap — see
 * {@code FcmService}/{@code MainActivity}): every {@link LinkedinReadyDraftEntity} the model has
 * drafted but nobody has sent yet, editable inline, with a Send button that approves it on the
 * webapp — the Chrome extension's own fast poll picks the approval up and actually clicks Send in
 * the browser (only it can, see {@code PushNotificationService}/{@code LinkedinReadyDraft}'s
 * Javadoc for the full round-trip).
 */
public class NotificationFragment extends Fragment implements LinkedinReadyDraftAdapter.DraftListener {

    private static final String ARG_OPEN_DRAFT_ID = "open_draft_id";

    /** Delays (ms) for the best-effort follow-up syncs after a successful approve-send — long enough to cover the extension's ~3s fast poll plus the browser actually clicking Send, so the row disappearing from this list gives near-real-time confirmation without a dedicated push-back channel. */
    private static final long[] REFRESH_DELAYS_MS = {4000, 8000, 15000};

    private LinkedinReadyDraftAdapter adapter;
    private AppDatabase db;
    private SyncManager syncManager;
    private ExecutorService executor;
    private RecyclerView recyclerView;
    private TextView emptyView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static NotificationFragment newInstance(long openDraftId) {
        NotificationFragment fragment = new NotificationFragment();
        Bundle args = new Bundle();
        args.putLong(ARG_OPEN_DRAFT_ID, openDraftId);
        fragment.setArguments(args);
        return fragment;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_notifications, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        db = AppDatabase.get(requireContext());
        syncManager = new SyncManager(requireContext());
        executor = Executors.newSingleThreadExecutor();

        adapter = new LinkedinReadyDraftAdapter();
        adapter.setListener(this);

        long openDraftId = getArguments() != null ? getArguments().getLong(ARG_OPEN_DRAFT_ID, -1) : -1;
        if (openDraftId >= 0) {
            adapter.requestScrollTo(openDraftId);
        }

        recyclerView = view.findViewById(R.id.rv_notifications);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        recyclerView.setAdapter(adapter);
        emptyView = view.findViewById(R.id.tv_notifications_empty);

        db.linkedinReadyDraftDao().allLive().observe(getViewLifecycleOwner(), drafts -> {
            adapter.setItems(drafts);
            emptyView.setVisibility(drafts == null || drafts.isEmpty() ? View.VISIBLE : View.GONE);
            Long scrollPosition = adapter.consumePendingScrollPosition();
            if (scrollPosition != null) {
                recyclerView.scrollToPosition(scrollPosition.intValue());
            }
        });

        // A push just fired because a draft became ready — refresh immediately rather than waiting
        // for the periodic background sync, so tapping the notification shows current data right away.
        requestBackgroundSync();
    }

    @Override
    public void onSend(LinkedinReadyDraftEntity draft, String editedText) {
        adapter.setSending(draft.id, true);
        executor.execute(() -> {
            String host = syncManager.resolveHost();
            if (host == null) {
                mainHandler.post(() -> {
                    adapter.setSending(draft.id, false);
                    Toast.makeText(requireContext(), R.string.notification_send_failed, Toast.LENGTH_SHORT).show();
                });
                return;
            }
            try {
                SyncApiService api = syncManager.apiFor(host);
                Map<String, String> body = new HashMap<>();
                if (editedText != null && !editedText.equals(draft.replyText)) {
                    body.put("text", editedText);
                }
                retrofit2.Response<Map<String, Object>> response = api.approveLinkedinDraftSend(draft.id, body).execute();
                if (!response.isSuccessful()) {
                    throw new java.io.IOException("HTTP " + response.code());
                }
                scheduleFollowUpSyncs();
            } catch (Exception e) {
                mainHandler.post(() -> {
                    adapter.setSending(draft.id, false);
                    Toast.makeText(requireContext(), R.string.notification_send_failed, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /** Kicks off one immediate sync (off this method's caller thread) — best-effort, failures are silent since the periodic scheduler will retry regardless. */
    private void requestBackgroundSync() {
        executor.execute(() -> syncManager.syncNow());
    }

    private void scheduleFollowUpSyncs() {
        for (long delay : REFRESH_DELAYS_MS) {
            mainHandler.postDelayed(() -> {
                if (isAdded()) executor.execute(() -> syncManager.syncNow());
            }, delay);
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        mainHandler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }
}
