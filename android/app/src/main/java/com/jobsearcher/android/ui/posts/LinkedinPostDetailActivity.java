package com.jobsearcher.android.ui.posts;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Separate window for one saved LinkedIn post: the post itself on top, its comment tree below
 * (replies indented under their parent). Observes the Room row, so a sync that refreshes the post's
 * comments while the screen is open updates it live; if the post gets deleted the screen closes.
 */
public class LinkedinPostDetailActivity extends AppCompatActivity {

    private static final String EXTRA_POST_ID = "linkedin_post_id";

    // Parses the comment-tree JSON off the UI thread; single-threaded so successive Room emissions apply in order.
    private final ExecutorService parseExecutor = Executors.newSingleThreadExecutor();

    public static Intent intent(Context context, long postId) {
        return new Intent(context, LinkedinPostDetailActivity.class).putExtra(EXTRA_POST_ID, postId);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_linkedin_post_detail);

        // Edge-to-edge: pad the toolbar by the status bar and the list by the navigation bar.
        View toolbar = findViewById(R.id.linkedin_post_detail_toolbar);
        RecyclerView list = findViewById(R.id.rv_linkedin_post_detail);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.linkedin_post_detail_root), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            toolbar.setPadding(toolbar.getPaddingLeft(), bars.top + dp(8), toolbar.getPaddingRight(), toolbar.getPaddingBottom());
            list.setPadding(list.getPaddingLeft(), list.getPaddingTop(), list.getPaddingRight(), bars.bottom + dp(8));
            return insets;
        });

        findViewById(R.id.btn_linkedin_post_back).setOnClickListener(v -> finish());

        LinkedinPostDetailAdapter adapter = new LinkedinPostDetailAdapter();
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);

        long postId = getIntent().getLongExtra(EXTRA_POST_ID, -1);
        AppDatabase.get(this).linkedinPostDao().liveById(postId).observe(this, post -> {
            if (post == null || post.pendingDelete) {
                finish();
                return;
            }
            parseExecutor.execute(() -> {
                List<LinkedinCommentTree.Node> comments = LinkedinCommentTree.flatten(post.commentsJson);
                runOnUiThread(() -> {
                    if (!isDestroyed()) adapter.setPost(post, comments);
                });
            });
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        parseExecutor.shutdownNow();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
