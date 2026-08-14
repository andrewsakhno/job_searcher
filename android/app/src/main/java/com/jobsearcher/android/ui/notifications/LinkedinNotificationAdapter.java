package com.jobsearcher.android.ui.notifications;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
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
import com.jobsearcher.android.db.entity.LinkedinNotificationEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * Read-only history row per {@link LinkedinNotificationEntity} — no edit/send controls (that's
 * {@code LinkedinReadyDraftAdapter}'s job for the still-pending Notification tab), just the
 * contact/status/folder pills plus the drafted message, pill-styled like {@code VacancyAdapter}.
 */
public class LinkedinNotificationAdapter extends RecyclerView.Adapter<LinkedinNotificationAdapter.NotificationViewHolder> {

    // Pill colors mirror VacancyAdapter's (webapp vacancies.css palette).
    private static final int NEUTRAL_BG   = Color.parseColor("#F0F0F0");
    private static final int NEUTRAL_TEXT = Color.parseColor("#212529");
    private static final int SENT_BG      = Color.parseColor("#198754");
    private static final int PENDING_BG   = Color.parseColor("#FFC107");
    private static final int PENDING_TEXT = Color.parseColor("#212529");
    private static final int SOURCE_BG    = Color.parseColor("#6C757D");

    private List<LinkedinNotificationEntity> items = new ArrayList<>();

    public void setItems(List<LinkedinNotificationEntity> items) {
        this.items = items != null ? items : new ArrayList<>();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public NotificationViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_linkedin_notification, parent, false);
        return new NotificationViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull NotificationViewHolder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class NotificationViewHolder extends RecyclerView.ViewHolder {
        final FlexboxLayout flHeader;
        final TextView tvText, tvTime;

        NotificationViewHolder(View itemView) {
            super(itemView);
            flHeader = itemView.findViewById(R.id.fl_notification_header);
            tvText   = itemView.findViewById(R.id.tv_notification_text);
            tvTime   = itemView.findViewById(R.id.tv_notification_time);
        }

        void bind(LinkedinNotificationEntity n) {
            Context ctx = itemView.getContext();

            flHeader.removeAllViews();
            String contact = n.contactName != null && !n.contactName.isEmpty()
                ? n.contactName : ctx.getString(R.string.notification_unknown_contact);
            flHeader.addView(makePill(ctx, contact, NEUTRAL_BG, NEUTRAL_TEXT));

            boolean sent = n.sent;
            TextView statusPill = sent
                ? makePill(ctx, ctx.getString(R.string.linkedin_notification_sent), SENT_BG, Color.WHITE)
                : makePill(ctx, ctx.getString(R.string.linkedin_notification_pending), PENDING_BG, PENDING_TEXT);
            flHeader.addView(statusPill);

            if (n.folder != null && !n.folder.isEmpty()) {
                flHeader.addView(makePill(ctx, n.folder, SOURCE_BG, Color.WHITE));
            }

            tvText.setText(n.replyText);
            tvTime.setText(formatTimestamp(sent ? n.sentAt : n.insertedAt));
        }

        private String formatTimestamp(String raw) {
            if (raw == null) return "";
            try {
                return raw.substring(0, 16).replace('T', ' ');
            } catch (Exception e) {
                return raw;
            }
        }

        private TextView makePill(Context ctx, String text, int bgColor, int textColor) {
            TextView tv = new TextView(ctx);
            tv.setText(text);
            tv.setTextColor(textColor);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            tv.setGravity(Gravity.CENTER_VERTICAL);
            int padH = dp(ctx, 8), padV = dp(ctx, 3);
            tv.setPadding(padH, padV, padH, padV);
            tv.setSingleLine(true);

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

        private int dp(Context ctx, int dp) {
            return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
        }
    }
}
