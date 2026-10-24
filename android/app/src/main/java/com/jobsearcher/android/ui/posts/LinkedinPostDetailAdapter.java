package com.jobsearcher.android.ui.posts;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.flexbox.FlexboxLayout;
import com.jobsearcher.android.R;
import com.jobsearcher.android.db.entity.LinkedinPostEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * The detail screen's single list: position 0 is the post itself (header), the rest are its comments
 * flattened depth-first by {@link LinkedinCommentTree}, indented by depth. A RecyclerView, so even
 * hundreds of comments only ever inflate the visible rows.
 */
class LinkedinPostDetailAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int TYPE_POST = 0;
    private static final int TYPE_COMMENT = 1;
    private static final int INDENT_DP = 16;

    private LinkedinPostEntity post;
    private List<LinkedinCommentTree.Node> comments = new ArrayList<>();

    /** {@code comments} must be pre-flattened off the UI thread via {@link LinkedinCommentTree#flatten}. */
    void setPost(LinkedinPostEntity post, List<LinkedinCommentTree.Node> comments) {
        this.post = post;
        this.comments = comments != null ? comments : new ArrayList<>();
        notifyDataSetChanged();
    }

    @Override
    public int getItemViewType(int position) {
        return position == 0 ? TYPE_POST : TYPE_COMMENT;
    }

    @Override
    public int getItemCount() {
        return post == null ? 0 : 1 + comments.size();
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_POST) {
            return new PostHolder(inflater.inflate(R.layout.item_linkedin_post_detail_header, parent, false));
        }
        return new CommentHolder(inflater.inflate(R.layout.item_linkedin_comment, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (holder instanceof PostHolder) ((PostHolder) holder).bind(post, comments.size());
        else ((CommentHolder) holder).bind(comments.get(position - 1));
    }

    static class PostHolder extends RecyclerView.ViewHolder {
        final FlexboxLayout header;
        final TextView tvText, tvMeta, tvOpen, tvCommentsHeader;

        PostHolder(View v) {
            super(v);
            header = v.findViewById(R.id.fl_detail_header);
            tvText = v.findViewById(R.id.tv_detail_text);
            tvMeta = v.findViewById(R.id.tv_detail_meta);
            tvOpen = v.findViewById(R.id.tv_detail_open);
            tvCommentsHeader = v.findViewById(R.id.tv_detail_comments_header);
        }

        void bind(LinkedinPostEntity post, int commentCount) {
            Context ctx = itemView.getContext();
            header.removeAllViews();
            if (!TextUtils.isEmpty(post.searchKeywords)) header.addView(pill(ctx, post.searchKeywords, Color.parseColor("#0A66C2"), Color.WHITE));
            String author = !TextUtils.isEmpty(post.author) ? post.author : ctx.getString(R.string.linkedin_posts_unknown_author);
            TextView authorPill = pill(ctx, author, Color.parseColor("#F0F0F0"), Color.parseColor("#212529"));
            if (!TextUtils.isEmpty(post.authorUrl)) authorPill.setOnClickListener(v -> openUrl(ctx, post.authorUrl));
            header.addView(authorPill);
            if (!TextUtils.isEmpty(post.authorHeadline)) header.addView(pill(ctx, post.authorHeadline, Color.parseColor("#6C757D"), Color.WHITE));

            tvText.setText(post.text);

            List<String> meta = new ArrayList<>();
            if (!TextUtils.isEmpty(post.postedAtText)) meta.add(post.postedAtText);
            if (post.reactionsCount != null) meta.add(ctx.getString(R.string.linkedin_posts_reactions_count, post.reactionsCount));
            tvMeta.setText(TextUtils.join(" · ", meta));
            tvMeta.setVisibility(meta.isEmpty() ? View.GONE : View.VISIBLE);

            tvOpen.setVisibility(TextUtils.isEmpty(post.postUrl) ? View.GONE : View.VISIBLE);
            tvOpen.setOnClickListener(v -> openUrl(ctx, post.postUrl));

            tvCommentsHeader.setText(commentCount == 0
                ? ctx.getString(R.string.linkedin_post_no_comments)
                : ctx.getString(R.string.linkedin_post_comments_header, commentCount));
        }
    }

    static class CommentHolder extends RecyclerView.ViewHolder {
        final View root;
        final TextView tvAuthor, tvHeadline, tvText, tvMeta;

        CommentHolder(View v) {
            super(v);
            root = v.findViewById(R.id.comment_root);
            tvAuthor = v.findViewById(R.id.tv_comment_author);
            tvHeadline = v.findViewById(R.id.tv_comment_headline);
            tvText = v.findViewById(R.id.tv_comment_text);
            tvMeta = v.findViewById(R.id.tv_comment_meta);
        }

        void bind(LinkedinCommentTree.Node node) {
            Context ctx = itemView.getContext();
            root.setPadding(dp(ctx, INDENT_DP) * node.depth, 0, 0, 0);
            tvAuthor.setText(!TextUtils.isEmpty(node.author) ? node.author : ctx.getString(R.string.linkedin_posts_unknown_author));
            tvHeadline.setText(node.authorHeadline);
            tvHeadline.setVisibility(TextUtils.isEmpty(node.authorHeadline) ? View.GONE : View.VISIBLE);
            tvText.setText(node.text);

            List<String> meta = new ArrayList<>();
            if (!TextUtils.isEmpty(node.postedAtText)) meta.add(node.postedAtText);
            if (node.likes != null && node.likes > 0) meta.add("👍 " + node.likes);
            tvMeta.setText(TextUtils.join(" · ", meta));
            tvMeta.setVisibility(meta.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private static void openUrl(Context ctx, String url) {
        if (TextUtils.isEmpty(url)) return;
        ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private static TextView pill(Context ctx, String text, int bgColor, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(ctx, 8), padV = dp(ctx, 3);
        tv.setPadding(padH, padV, padH, padV);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bgColor);
        d.setCornerRadius(dp(ctx, 4));
        tv.setBackground(d);
        FlexboxLayout.LayoutParams lp = new FlexboxLayout.LayoutParams(
            FlexboxLayout.LayoutParams.WRAP_CONTENT, FlexboxLayout.LayoutParams.WRAP_CONTENT);
        int m = dp(ctx, 1);
        lp.setMargins(m, m, m, m);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static int dp(Context ctx, int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }
}
