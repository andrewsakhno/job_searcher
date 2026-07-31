package com.jobsearcher.android.ui.applications;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.jobsearcher.android.R;
import com.jobsearcher.android.db.entity.EmailMatchEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Applied vacancies, each with a colored status pill derived from its latest Gmail-reply match.
 * The "jobId → latest match" reduce is computed in the fragment and handed in via
 * {@link #setLatestByJobId}; this adapter only renders it.
 */
public class ApplicationAdapter extends RecyclerView.Adapter<ApplicationAdapter.ApplicationViewHolder> {

    // Pill colors mirror the webapp's applications status badges.
    private static final int INTERVIEW_BG   = Color.parseColor("#D1E7DD");
    private static final int INTERVIEW_TEXT  = Color.parseColor("#0A3622");
    private static final int REJECTION_BG   = Color.parseColor("#FAE1E3");
    private static final int REJECTION_TEXT  = Color.parseColor("#842029");
    private static final int OTHER_BG       = Color.parseColor("#F8F9FA");
    private static final int OTHER_TEXT      = Color.parseColor("#212529");
    private static final int NONE_BG        = Color.parseColor("#F8F9FA");
    private static final int NONE_TEXT       = Color.parseColor("#6C757D");

    public interface ApplicationListener {
        void onRowTap(VacancyEntity vacancy);
    }

    private List<VacancyEntity> items = new ArrayList<>();
    private Map<String, EmailMatchEntity> latestByJobId = new HashMap<>();
    private ApplicationListener listener;

    public void setItems(List<VacancyEntity> items) {
        this.items = items != null ? items : new ArrayList<>();
        notifyDataSetChanged();
    }

    public void setLatestByJobId(Map<String, EmailMatchEntity> latestByJobId) {
        this.latestByJobId = latestByJobId != null ? latestByJobId : new HashMap<>();
        notifyDataSetChanged();
    }

    public void setListener(ApplicationListener listener) {
        this.listener = listener;
    }

    @NonNull
    @Override
    public ApplicationViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_application_row, parent, false);
        return new ApplicationViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ApplicationViewHolder holder, int position) {
        holder.bind(items.get(position), latestByJobId.get(items.get(position).jobId));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class ApplicationViewHolder extends RecyclerView.ViewHolder {
        final TextView tvTitle, tvCompany, tvAppliedAt, tvStatus;

        ApplicationViewHolder(View itemView) {
            super(itemView);
            tvTitle     = itemView.findViewById(R.id.tv_app_title);
            tvCompany   = itemView.findViewById(R.id.tv_app_company);
            tvAppliedAt = itemView.findViewById(R.id.tv_app_applied_at);
            tvStatus    = itemView.findViewById(R.id.tv_app_status);
        }

        void bind(VacancyEntity v, EmailMatchEntity match) {
            Context ctx = itemView.getContext();
            tvTitle.setText(v.title != null ? v.title : "");
            tvCompany.setText(v.company != null ? v.company : "");
            tvAppliedAt.setText(formatDate(v.appliedAt));

            // Latest-match classification → colored status pill. A missing match, or a match with a
            // null classification, both render as the neutral "no reply yet" placeholder.
            String classification = match != null ? match.classification : null;
            int bg, text, labelRes;
            if ("INTERVIEW".equals(classification)) {
                bg = INTERVIEW_BG; text = INTERVIEW_TEXT; labelRes = R.string.app_status_interview;
            } else if ("REJECTION".equals(classification)) {
                bg = REJECTION_BG; text = REJECTION_TEXT; labelRes = R.string.app_status_rejection;
            } else if ("OTHER".equals(classification)) {
                bg = OTHER_BG; text = OTHER_TEXT; labelRes = R.string.app_status_other;
            } else {
                bg = NONE_BG; text = NONE_TEXT; labelRes = R.string.app_status_none;
            }
            tvStatus.setText(ctx.getString(labelRes));
            tvStatus.setTextColor(text);
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(bg);
            pill.setCornerRadius(dp(ctx, 12));
            tvStatus.setBackground(pill);

            itemView.setOnClickListener(view -> {
                if (listener != null) listener.onRowTap(v);
            });
        }
    }

    /** ISO {@code LocalDateTime.toString()} → date-only "yyyy-MM-dd"; falls back to the raw string. */
    private static String formatDate(String iso) {
        if (iso == null) return "";
        try {
            return iso.substring(0, 10);
        } catch (Exception e) {
            return iso;
        }
    }

    private static float dp(Context ctx, int dp) {
        return dp * ctx.getResources().getDisplayMetrics().density;
    }
}
