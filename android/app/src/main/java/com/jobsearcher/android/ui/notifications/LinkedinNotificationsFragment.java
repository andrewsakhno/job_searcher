package com.jobsearcher.android.ui.notifications;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.network.SyncManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "LinkedIn Notifications" tab (drawer) — read-only history of every LinkedIn assistant message
 * ever drafted (confident=true only), newest first, mirrored from the webapp on every sync. Unlike
 * {@link NotificationFragment}'s pending-action mirror, a row here never disappears after it's sent.
 */
public class LinkedinNotificationsFragment extends Fragment {

    private LinkedinNotificationAdapter adapter;
    private AppDatabase db;
    private SyncManager syncManager;
    private ExecutorService executor;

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

        RecyclerView recyclerView = view.findViewById(R.id.rv_linkedin_notifications);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        recyclerView.setAdapter(adapter);
        TextView emptyView = view.findViewById(R.id.tv_linkedin_notifications_empty);

        db.linkedinNotificationDao().allLive().observe(getViewLifecycleOwner(), notifications -> {
            adapter.setItems(notifications);
            emptyView.setVisibility(notifications == null || notifications.isEmpty() ? View.VISIBLE : View.GONE);
        });

        executor.execute(() -> syncManager.syncNow());
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        executor.shutdownNow();
    }
}
