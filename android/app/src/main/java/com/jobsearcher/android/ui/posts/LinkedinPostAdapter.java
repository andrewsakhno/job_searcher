package com.jobsearcher.android.ui.posts;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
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

/** Pill list of saved LinkedIn posts; a tap opens {@link LinkedinPostDetailActivity} with the comment tree. */
public class LinkedinPostAdapter extends RecyclerView.Adapter<LinkedinPostAdapter.ViewHolder> {

    private static final int KEYWORDS_BG = Color.parseColor("#0A66C2");
    private static final int AUTHOR_BG = Color.parseColor("#F0F0F0");
    private static final int AUTHOR_TEXT = Color.parseColor("#212529");
    private static final int HEADLINE_BG = Color.parseColor("#6C757D");

    public interface OnPostClickListener {
        void onPostClick(LinkedinPostEntity post);
    }

    private final OnPostClickListener clickListener;
    private List<LinkedinPostEntity> items = new ArrayList<>();

    public LinkedinPostAdapter(OnPostClickListener clickListener) {
        this.clickListener = clickListener;
    }

    public void setItems(List<LinkedinPostEntity> items) {
        this.items = items != null ? items : new ArrayList<>();
        notifyDataSetChanged();
    }

    public LinkedinPostEntity getItem(int position) {
        return position >= 0 && position < items.size() ? items.get(position) : null;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_linkedin_post, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class ViewHolder extends RecyclerView.ViewHolder {
        final FlexboxLayout header;
        final TextView tvText, tvMeta;

        ViewHolder(View itemView) {
            super(itemView);
            header = itemView.findViewById(R.id.fl_linkedin_post_header);
            tvText = itemView.findViewById(R.id.tv_linkedin_post_text);
            tvMeta = itemView.findViewById(R.id.tv_linkedin_post_meta);
        }

        void bind(LinkedinPostEntity post) {
            Context ctx = itemView.getContext();
            header.removeAllViews();
            if (!TextUtils.isEmpty(post.searchKeywords)) {
                header.addView(makePill(ctx, post.searchKeywords, KEYWORDS_BG, Color.WHITE));
            }
            String author = !TextUtils.isEmpty(post.author) ? post.author : ctx.getString(R.string.linkedin_posts_unknown_author);
            header.addView(makePill(ctx, author, AUTHOR_BG, AUTHOR_TEXT));
            if (!TextUtils.isEmpty(post.authorHeadline)) {
                header.addView(makePill(ctx, post.authorHeadline, HEADLINE_BG, Color.WHITE));
            }

            tvText.setText(post.text);

            List<String> meta = new ArrayList<>();
            if (!TextUtils.isEmpty(post.postedAtText)) meta.add(post.postedAtText);
            if (post.reactionsCount != null) meta.add(ctx.getString(R.string.linkedin_posts_reactions_count, post.reactionsCount));
            if (post.commentsCount != null) meta.add(ctx.getString(R.string.linkedin_posts_comments_count, post.commentsCount));
            tvMeta.setText(TextUtils.join(" · ", meta));
            tvMeta.setVisibility(meta.isEmpty() ? View.GONE : View.VISIBLE);

            itemView.setOnClickListener(v -> clickListener.onPostClick(post));
        }
    }

    private static TextView makePill(Context ctx, String text, int bgColor, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(ctx, 8), padV = dp(ctx, 3);
        tv.setPadding(padH, padV, padH, padV);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setMaxWidth(dp(ctx, 260));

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
