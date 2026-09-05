package com.jobsearcher.android.ui.fbgroups;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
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
import com.jobsearcher.android.db.entity.FacebookPostEntity;
import com.jobsearcher.android.network.SyncManager;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bottom nav's "FB Groups" tab — pill list of recent Facebook group posts, mirroring the webapp's
 * {@code /fbgroups} page. Room-backed via {@code FacebookPostDao#allLive()}, full-replace on every
 * sync (see {@code SyncManager#applyFacebookPosts}), same pattern as the LinkedIn Notifications
 * tab's pill rows. A swipe deletes a post ({@link #attachSwipeToDelete}), same locally-owned
 * pending-flag idiom as {@code LinkedinNotificationsFragment#attachSwipeToDismiss}: the row hides
 * immediately (the DAO query excludes {@code pending_delete}), the id rides the next sync's
 * {@code SyncRequest#facebookPostDeletions}, and the webapp soft-deletes the post server-side
 * (mirroring the webapp fbgroups page's own delete icon, see {@code FacebookPostManager#markDeleted}).
 * The min-relevance filter row is client-side only (no persistence, no server round-trip) — it
 * re-filters whatever {@code FacebookPostDao#allLive()} last emitted, keeping unscored posts (null
 * score) visible same as the webapp's {@code FacebookPostSpecService} does. Pull-down refreshes this
 * tab only, via the scoped {@code SyncManager#syncFacebookPostsOnly()} (its own {@code POST
 * /api/sync/facebook-posts} endpoint) rather than a full {@code syncNow()} — it pushes any pending
 * deletions/hidden/useful flags and pulls a fresh posts snapshot without touching
 * vacancies/notes/filters/etc. The pill's "Скрыть" button is the same locally-owned pending-flag
 * idiom as the swipe gesture ({@code FacebookPostDao#hide}/{@code pending_hidden}), just triggered
 * from a button instead of a swipe; "Полезно" ({@code FacebookPostDao#markUseful}/{@code
 * pending_useful}) doesn't hide the row, only flags it — see {@link FacebookPostAdapter.PostActionListener}.
 * Either push, once it reaches the webapp, also triggers that post's relevance recalculation
 * server-side (see {@code FacebookPostManager#markHidden}/{@code #markUseful}).
 */
public class FacebookPostsFragment extends Fragment {

    private FacebookPostAdapter adapter;
    private AppDatabase db;
    private SyncManager syncManager;
    private ExecutorService executor;
    private List<FacebookPostEntity> allPosts = new ArrayList<>();
    private int minRelevance = 0;
    private TextView emptyView;
    private TextView countView;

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

        adapter = new FacebookPostAdapter(db.facebookPostTranslationDao(), executor, new FacebookPostAdapter.PostActionListener() {
            @Override
            public void onMarkUseful(long postId) {
                executor.execute(() -> db.facebookPostDao().markUseful(postId));
            }

            @Override
            public void onHide(long postId) {
                executor.execute(() -> db.facebookPostDao().hide(postId));
            }
        });

        RecyclerView recyclerView = view.findViewById(R.id.rv_facebook_posts);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        recyclerView.setAdapter(adapter);
        attachSwipeToDelete(recyclerView);
        emptyView = view.findViewById(R.id.tv_facebook_posts_empty);
        countView = view.findViewById(R.id.tv_facebook_posts_count);

        // Pull-down: scoped FB-posts-only sync (pushes swipe-deletions, pulls a fresh snapshot),
        // never a full SyncManager#syncNow() — this tab's refresh must not touch vacancies/notes/etc.
        // Routed through MainActivity#requestFacebookPostsSync (same pattern as the Vacancies tab's
        // pull-to-refresh) so the shared status bar shows "searching for webapp" then "syncing with
        // host" while this runs, instead of just the spinner with no feedback.
        SwipeRefreshLayout swipeRefresh = view.findViewById(R.id.swipe_refresh_facebook_posts);
        swipeRefresh.setOnRefreshListener(() -> {
            Runnable finishRefresh = () -> swipeRefresh.setRefreshing(false);
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).requestFacebookPostsSync(finishRefresh);
            } else {
                executor.execute(() -> {
                    syncManager.syncFacebookPostsOnly();
                    finishRefresh.run();
                });
            }
        });
        swipeRefresh.setOnChildScrollUpCallback((parent, child) -> recyclerView.canScrollVertically(-1));

        EditText etRelevanceFilter = view.findViewById(R.id.et_relevance_filter);
        view.findViewById(R.id.btn_relevance_filter_apply).setOnClickListener(v -> {
            String raw = etRelevanceFilter.getText().toString();
            try {
                minRelevance = TextUtils.isEmpty(raw) ? 0 : Integer.parseInt(raw);
            } catch (NumberFormatException e) {
                minRelevance = 0;
            }
            applyFilter();
        });

        db.facebookPostDao().allLive().observe(getViewLifecycleOwner(), posts -> {
            allPosts = posts != null ? posts : new ArrayList<>();
            applyFilter();
        });

        executor.execute(() -> syncManager.syncNow());
    }

    /**
     * A swipe on any row deletes the post — sets the local {@code pending_delete} flag (hides it
     * immediately, since {@code FacebookPostDao#allLive()} excludes it) and lets the next sync push
     * the id up via {@code SyncRequest#facebookPostDeletions}, which the webapp applies as the same
     * soft-delete the {@code /fbgroups} page's own delete icon does ({@code FacebookPostManager#markDeleted}).
     */
    private void attachSwipeToDelete(RecyclerView rv) {
        ItemTouchHelper helper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                0, ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT) {
            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder,
                                   @NonNull RecyclerView.ViewHolder target) {
                return false;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
                int position = viewHolder.getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION) return;
                FacebookPostEntity post = adapter.getItem(position);
                if (post == null) return;
                executor.execute(() -> db.facebookPostDao().delete(post.id));
            }
        });
        helper.attachToRecyclerView(rv);
    }

    /** Hides posts whose {@code relevanceScore} is lower than {@link #minRelevance} — unscored (null) posts always stay visible, same as the webapp's {@code FacebookPostSpecService}. */
    private void applyFilter() {
        List<FacebookPostEntity> filtered;
        if (minRelevance <= 0) {
            filtered = allPosts;
        } else {
            filtered = new ArrayList<>();
            for (FacebookPostEntity post : allPosts) {
                if (post.relevanceScore == null || post.relevanceScore >= minRelevance) {
                    filtered.add(post);
                }
            }
        }
        adapter.setItems(filtered);
        emptyView.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
        countView.setText(getString(R.string.fbgroups_visible_count, filtered.size()));
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        executor.shutdownNow();
    }
}
