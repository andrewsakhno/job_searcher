package com.jobsearcher.android.ui.posts;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.jobsearcher.android.MainActivity;
import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.LinkedinPostEntity;
import com.jobsearcher.android.network.SyncManager;
import com.jobsearcher.android.ui.CardShatterView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The "LinkedIn" source of the Posts tab: pills for every post an external model saved on the webapp
 * (the {@code linkedin_save_posts} MCP tool). Room-backed ({@code LinkedinPostDao#allLive}), filled by the
 * outbox/inbox sync. A swipe deletes a post the same locally-owned way the Facebook list does; a tap opens
 * {@link LinkedinPostDetailActivity}. Pull-to-refresh runs the shared Posts-tab sync.
 */
public class LinkedinPostsFragment extends Fragment {

    private LinkedinPostAdapter adapter;
    private AppDatabase db;
    private SyncManager syncManager;
    private ExecutorService executor;
    private TextView emptyView;
    private TextView countView;
    private FrameLayout shatterOverlay;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_linkedin_posts, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        db = AppDatabase.get(requireContext());
        syncManager = new SyncManager(requireContext());
        executor = Executors.newSingleThreadExecutor();

        adapter = new LinkedinPostAdapter(post -> startActivity(LinkedinPostDetailActivity.intent(requireContext(), post.id)));
        RecyclerView recyclerView = view.findViewById(R.id.rv_linkedin_posts);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        recyclerView.setAdapter(adapter);
        shatterOverlay = view.findViewById(R.id.shatter_overlay_linkedin_posts);
        emptyView = view.findViewById(R.id.tv_linkedin_posts_empty);
        countView = view.findViewById(R.id.tv_linkedin_posts_count);
        attachSwipeToDelete(recyclerView);

        SwipeRefreshLayout swipeRefresh = view.findViewById(R.id.swipe_refresh_linkedin_posts);
        swipeRefresh.setOnRefreshListener(() -> {
            Runnable finishRefresh = () -> swipeRefresh.setRefreshing(false);
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).requestFacebookPostsSync(finishRefresh);
            } else {
                executor.execute(() -> {
                    syncManager.syncFacebookPostsOnly();
                    // setRefreshing touches a View, so it must run back on the UI thread.
                    swipeRefresh.post(finishRefresh);
                });
            }
        });
        swipeRefresh.setOnChildScrollUpCallback((parent, child) -> recyclerView.canScrollVertically(-1));

        db.linkedinPostDao().allLive().observe(getViewLifecycleOwner(), posts -> {
            adapter.setItems(posts);
            int size = posts != null ? posts.size() : 0;
            emptyView.setVisibility(size == 0 ? View.VISIBLE : View.GONE);
            countView.setText(getString(R.string.fbgroups_visible_count, size));
        });

        executor.execute(() -> syncManager.syncNow());
    }

    private void attachSwipeToDelete(RecyclerView rv) {
        new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT) {
            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder,
                                  @NonNull RecyclerView.ViewHolder target) {
                return false;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
                LinkedinPostEntity post = adapter.getItem(viewHolder.getBindingAdapterPosition());
                if (post == null) return;
                CardShatterView.spawnOver(requireContext(), shatterOverlay, viewHolder.itemView);
                executor.execute(() -> db.linkedinPostDao().delete(post.id));
            }
        }).attachToRecyclerView(rv);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        executor.shutdownNow();
    }
}
