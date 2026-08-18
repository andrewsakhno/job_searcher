package com.jobsearcher.android.ui.fbgroups;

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
 * Bottom nav's "FB Groups" tab — read-only pill list of recent Facebook group posts, mirroring the
 * webapp's {@code /fbgroups} page. Room-backed via {@code FacebookPostDao#allLive()}, full-replace
 * on every sync (see {@code SyncManager#applyFacebookPosts}), same pattern as the LinkedIn
 * Notifications tab's pill rows minus any actionable/swipe state — there is none here.
 */
public class FacebookPostsFragment extends Fragment {

    private FacebookPostAdapter adapter;
    private AppDatabase db;
    private SyncManager syncManager;
    private ExecutorService executor;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_facebook_posts, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        db = AppDatabase.get(requireContext());
        syncManager = new SyncManager(requireContext());
        executor = Executors.newSingleThreadExecutor();

        adapter = new FacebookPostAdapter(db.facebookPostTranslationDao(), executor);

        RecyclerView recyclerView = view.findViewById(R.id.rv_facebook_posts);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        recyclerView.setAdapter(adapter);
        TextView emptyView = view.findViewById(R.id.tv_facebook_posts_empty);

        db.facebookPostDao().allLive().observe(getViewLifecycleOwner(), posts -> {
            adapter.setItems(posts);
            emptyView.setVisibility(posts == null || posts.isEmpty() ? View.VISIBLE : View.GONE);
        });

        executor.execute(() -> syncManager.syncNow());
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        executor.shutdownNow();
    }
}
