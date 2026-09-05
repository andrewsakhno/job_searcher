package com.jobsearcher.android.ui.notifications;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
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
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.LinkedinNotificationEntity;
import com.jobsearcher.android.network.LinkedinAgentStatusClient;
import com.jobsearcher.android.network.LinkedinDraftActionWorker;
import com.jobsearcher.android.network.SyncManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Bottom nav's single "LinkedIn Notifications" tab (formerly two separate screens, one behind the
 * drawer for still-pending drafts and one here for read-only history — merged so a draft's card
 * simply changes shape in place as it resolves, instead of living on a different screen). Backed by
 * {@link LinkedinNotificationAdapter}'s two row types: an actionable row (editable text + Send) for
 * anything the model has drafted but nobody has acted on yet, degrading automatically to a read-only
 * pill once approved/sent (or opened directly from an FCM push tap — see {@code FcmService}/{@code
 * MainActivity}). A fixed, non-dismissible "Agent status" header sits above the list ({@link
 * #connectAgentStatusStream()}), live over SSE whenever the webapp is directly reachable. Only pill
 * rows are swipeable-to-dismiss ({@link #attachSwipeToDismiss}), same "actions row visible → not
 * swipeable" rule as {@code VacanciesFragment}.
 */
public class LinkedinNotificationsFragment extends Fragment implements LinkedinNotificationAdapter.DraftListener {

    private static final String ARG_OPEN_DRAFT_ID = "open_draft_id";

    private LinkedinNotificationAdapter adapter;
    private AppDatabase db;
    private SyncManager syncManager;
    private ExecutorService executor;
    private RecyclerView recyclerView;
    private TextView emptyView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Long scrollToId;

    // Fixed "Agent status" header (not a RecyclerView row) mirroring the webapp profile page's
    // LinkedIn Agent tab, live over the same agent-stream SSE endpoint whenever the phone can reach
    // the webapp directly.
    private final LinkedinAgentStatusClient agentStatusClient = new LinkedinAgentStatusClient();
    private View dotAgentStatus;
    private TextView tvAgentStatusText;
    private TextView tvAgentStatusMeta;
    private TextView tvAgentStatusDetail;

    public static LinkedinNotificationsFragment newInstance(long openDraftId) {
        LinkedinNotificationsFragment fragment = new LinkedinNotificationsFragment();
        Bundle args = new Bundle();
        args.putLong(ARG_OPEN_DRAFT_ID, openDraftId);
        fragment.setArguments(args);
        return fragment;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_linkedin_notifications, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        db = AppDatabase.get(requireContext());
        syncManager = new SyncManager(requireContext());
        executor = Executors.newSingleThreadExecutor();

        adapter = new LinkedinNotificationAdapter();
        adapter.setListener(this);

        scrollToId = getArguments() != null && getArguments().containsKey(ARG_OPEN_DRAFT_ID)
            ? getArguments().getLong(ARG_OPEN_DRAFT_ID, -1) : null;

        recyclerView = view.findViewById(R.id.rv_linkedin_notifications);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        recyclerView.setAdapter(adapter);
        attachSwipeToDismiss(recyclerView);
        emptyView = view.findViewById(R.id.tv_linkedin_notifications_empty);

        dotAgentStatus = view.findViewById(R.id.dot_agent_status);
        tvAgentStatusText = view.findViewById(R.id.tv_agent_status_text);
        tvAgentStatusMeta = view.findViewById(R.id.tv_agent_status_meta);
        tvAgentStatusDetail = view.findViewById(R.id.tv_agent_status_detail);
        setAgentStatusIdle();
        connectAgentStatusStream();

        db.linkedinNotificationDao().allLive().observe(getViewLifecycleOwner(), notifications -> {
            adapter.setItems(notifications);
            emptyView.setVisibility(notifications == null || notifications.isEmpty() ? View.VISIBLE : View.GONE);
            if (scrollToId != null && notifications != null) {
                for (int i = 0; i < notifications.size(); i++) {
                    if (notifications.get(i).id == scrollToId) {
                        recyclerView.scrollToPosition(i);
                        scrollToId = null;
                        break;
                    }
                }
            }
        });

        // A push just fired because a draft became ready — refresh immediately rather than waiting
        // for the periodic background sync, so tapping the notification shows current data right away.
        requestBackgroundSync();
    }

    /**
     * Only a pill row (approved, sent, or already dismissed-pending) can be swiped away — an
     * actionable row's edit box would make a horizontal swipe gesture ambiguous with text selection,
     * same reasoning as {@code VacanciesFragment} hiding the swipe on applied/dismissed cards.
     */
    private void attachSwipeToDismiss(RecyclerView rv) {
        ItemTouchHelper helper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(0, 0) {
            @Override
            public int getSwipeDirs(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
                int position = viewHolder.getBindingAdapterPosition();
                LinkedinNotificationEntity n = position == RecyclerView.NO_POSITION ? null : adapter.getItem(position);
                if (n == null || LinkedinNotificationAdapter.isActionable(n) || LinkedinNotificationAdapter.isQuestion(n)) return 0;
                return ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT;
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
                LinkedinNotificationEntity n = adapter.getItem(position);
                if (n == null) return;
                // The list is Room LiveData-backed, so this write alone makes the row disappear
                // (the DAO query excludes pending_dismiss) without any manual list recompute.
                executor.execute(() -> db.linkedinNotificationDao().dismiss(n.id));
            }
        });
        helper.attachToRecyclerView(rv);
    }

    @Override
    public void onSend(LinkedinNotificationEntity draft, String editedText) {
        String text = (editedText != null && !editedText.equals(draft.replyText)) ? editedText : null;
        enqueueAction(LinkedinDraftActionWorker.ACTION_SEND, draft.id, text);
    }

    /** The Notification tab's "Cancel" action — same {@code cancel} endpoint the webapp's Recent-activity chat view toggles. */
    @Override
    public void onCancel(LinkedinNotificationEntity draft) {
        enqueueAction(LinkedinDraftActionWorker.ACTION_CANCEL, draft.id, null);
    }

    @Override
    public void onAnswer(LinkedinNotificationEntity question, String answer) {
        enqueueAction(LinkedinDraftActionWorker.ACTION_ANSWER, question.id, answer);
    }

    /**
     * Enqueues the action as durable {@link LinkedinDraftActionWorker} work instead of running it on
     * this fragment's own executor — so switching tabs (bottom nav swapping this fragment out tears
     * that executor down in {@link #onDestroyView}) or the app being backgrounded can never cut the
     * send/cancel/answer HTTP call short. WorkManager owns the request independently of this
     * fragment's lifecycle and retries on its own if the webapp isn't reachable yet. The row's
     * "Sending…" state is just a best-effort UI reflection of that work while this fragment happens
     * to be visible — losing the observer early (view torn down mid-send) doesn't affect the actual
     * send, and the row's real state catches up on the next background sync regardless.
     */
    private void enqueueAction(String action, long id, String text) {
        adapter.setSending(id, true);
        Constraints constraints = new Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(LinkedinDraftActionWorker.class)
            .setInputData(LinkedinDraftActionWorker.inputFor(action, id, text))
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build();
        WorkManager workManager = WorkManager.getInstance(requireContext().getApplicationContext());
        workManager.enqueueUniqueWork(LinkedinDraftActionWorker.uniqueWorkName(id), ExistingWorkPolicy.REPLACE, request);
        workManager.getWorkInfoByIdLiveData(request.getId()).observe(getViewLifecycleOwner(), info -> {
            if (info == null || !info.getState().isFinished()) return;
            adapter.setSending(id, false);
            if (info.getState() == WorkInfo.State.FAILED) {
                Toast.makeText(requireContext(), R.string.notification_send_failed, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** Kicks off one immediate sync (off this method's caller thread) — best-effort, failures are silent since the periodic scheduler will retry regardless. */
    private void requestBackgroundSync() {
        executor.execute(() -> syncManager.syncNow());
    }

    /**
     * Resolves the webapp host (LAN scan / Tailscale fallback, same as a normal sync) and, if
     * reachable, opens the live agent-stream SSE connection so the status header above the list
     * updates the instant something happens — not just on the next periodic sync/FCM push. If the
     * webapp can't be reached right now, the header just shows an "offline" hint instead.
     */
    private void connectAgentStatusStream() {
        executor.execute(() -> {
            String host = syncManager.resolveHost();
            if (host == null) {
                mainHandler.post(this::setAgentStatusOffline);
                return;
            }
            agentStatusClient.connect(syncManager.baseUrlFor(host), (stage, contactName, detail) ->
                    updateAgentStatusUi(stage, contactName, detail));
        });
    }

    private void setAgentStatusIdle() {
        setAgentStatusDot(Color.GRAY);
        tvAgentStatusText.setText(R.string.linkedin_agent_status_idle);
        tvAgentStatusMeta.setText("");
        tvAgentStatusDetail.setText("");
    }

    private void setAgentStatusOffline() {
        setAgentStatusDot(Color.GRAY);
        tvAgentStatusText.setText(R.string.linkedin_agent_status_idle);
        tvAgentStatusMeta.setText("");
        tvAgentStatusDetail.setText(R.string.linkedin_agent_status_offline);
    }

    /** Mirrors {@code renderLinkedinAgentStatus} in the webapp's profile.js — same stage set, same labels. */
    private void updateAgentStatusUi(String stage, String contactName, String detail) {
        if (!isAdded()) return;
        int color;
        int labelRes;
        if ("started".equals(stage)) {
            color = Color.parseColor("#FFC107");
            labelRes = R.string.linkedin_agent_status_started;
        } else if ("drafted".equals(stage)) {
            color = Color.parseColor("#198754");
            labelRes = R.string.linkedin_agent_status_drafted;
        } else if ("needs-input".equals(stage)) {
            color = Color.parseColor("#0DCAF0");
            labelRes = R.string.linkedin_agent_status_needs_input;
        } else if ("sent".equals(stage)) {
            color = Color.parseColor("#198754");
            labelRes = R.string.linkedin_agent_status_sent;
        } else if ("error".equals(stage)) {
            color = Color.parseColor("#DC3545");
            labelRes = R.string.linkedin_agent_status_error;
        } else {
            color = Color.GRAY;
            labelRes = R.string.linkedin_agent_status_idle;
        }
        setAgentStatusDot(color);
        tvAgentStatusText.setText(labelRes);
        tvAgentStatusMeta.setText(contactName != null && !contactName.isEmpty() ? "— " + contactName : "");
        tvAgentStatusDetail.setText(detail != null ? detail : "");
    }

    private void setAgentStatusDot(int color) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        dotAgentStatus.setBackground(dot);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        agentStatusClient.close();
        mainHandler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }
}
