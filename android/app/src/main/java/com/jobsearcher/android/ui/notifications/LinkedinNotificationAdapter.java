package com.jobsearcher.android.ui.notifications;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.flexbox.FlexboxLayout;
import com.jobsearcher.android.R;
import com.jobsearcher.android.db.entity.LinkedinNotificationEntity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One merged list, three row shapes per {@link LinkedinNotificationEntity}: a row still awaiting
 * {@code approvedForSend}/{@code sent} ({@link #isActionable}) renders editable — text box plus a
 * "Send" button, same inline-edit shape as the old dedicated Notification tab; a row awaiting the
 * candidate's own input ({@link #isQuestion}, {@code needsAnswer}) renders the model's
 * {@code interpretation} plus a free-text answer box and an "Answer" button instead of a pre-filled
 * draft — see the backend's {@code LinkedinReadyDraft#isNeedsAnswer}; everything else (approved,
 * sent, or a resolved/dismissed-pending row) renders as a read-only pill, contact/status/folder pills
 * plus the message text, pill-styled like {@code VacancyAdapter}. A row degrades from actionable/
 * question to pill automatically the moment the webapp reports it approved/sent (next sync); only
 * pill rows are swipeable-to-dismiss (see {@code LinkedinNotificationsFragment#attachSwipeToDismiss}),
 * mirroring {@code VacancyAdapter}'s "actions row visible → not swipeable" rule.
 */
public class LinkedinNotificationAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int TYPE_ACTIONABLE = 0;
    private static final int TYPE_PILL = 1;
    private static final int TYPE_QUESTION = 2;

    public interface DraftListener {
        void onSend(LinkedinNotificationEntity draft, String editedText);
        void onAnswer(LinkedinNotificationEntity question, String answer);
        void onCancel(LinkedinNotificationEntity draft);
    }

    // Pill colors mirror VacancyAdapter's (webapp vacancies.css palette).
    private static final int NEUTRAL_BG   = Color.parseColor("#F0F0F0");
    private static final int NEUTRAL_TEXT = Color.parseColor("#212529");
    private static final int SENT_BG      = Color.parseColor("#198754");
    private static final int PENDING_BG   = Color.parseColor("#FFC107");
    private static final int PENDING_TEXT = Color.parseColor("#212529");
    private static final int SOURCE_BG    = Color.parseColor("#6C757D");
    private static final int CANCELLED_BG = Color.parseColor("#DC3545");

    private List<LinkedinNotificationEntity> items = new ArrayList<>();
    private final Set<Long> sendingIds = new HashSet<>();
    private DraftListener listener;

    public void setItems(List<LinkedinNotificationEntity> items) {
        this.items = items != null ? items : new ArrayList<>();
        notifyDataSetChanged();
    }

    public void setListener(DraftListener listener) {
        this.listener = listener;
    }

    /** Marks a row "Sending…" right after the approve-send call succeeds — cleared once the row's approvedForSend/sent catches up on a later sync, or on failure. */
    public void setSending(long id, boolean sending) {
        if (sending) sendingIds.add(id); else sendingIds.remove(id);
        notifyDataSetChanged();
    }

    /** Used by the fragment's swipe-to-dismiss ItemTouchHelper to inspect a row before allowing the swipe. */
    public LinkedinNotificationEntity getItem(int position) {
        return position >= 0 && position < items.size() ? items.get(position) : null;
    }

    /** Used by the fragment's swipe-to-dismiss ItemTouchHelper too, so both agree on what counts as "still pending". Excludes a question row — {@link #isQuestion} owns that shape — and a cancelled one, which renders as a read-only "Cancelled" pill instead since the extension will never send it. */
    public static boolean isActionable(LinkedinNotificationEntity e) {
        return !e.sent && !e.approvedForSend && !e.needsAnswer && !e.cancelled;
    }

    /** A row still awaiting the candidate's own answer — same "not swipeable while an edit box is showing" reasoning as {@link #isActionable}. */
    public static boolean isQuestion(LinkedinNotificationEntity e) {
        return e.needsAnswer && !e.sent;
    }

    @Override
    public int getItemViewType(int position) {
        LinkedinNotificationEntity item = items.get(position);
        if (isQuestion(item)) return TYPE_QUESTION;
        return isActionable(item) ? TYPE_ACTIONABLE : TYPE_PILL;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == TYPE_ACTIONABLE) {
            View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_linkedin_ready_draft, parent, false);
            return new ActionableViewHolder(view);
        }
        if (viewType == TYPE_QUESTION) {
            View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_linkedin_pending_question, parent, false);
            return new QuestionViewHolder(view);
        }
        View view = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_linkedin_notification, parent, false);
        return new PillViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        LinkedinNotificationEntity item = items.get(position);
        if (holder instanceof ActionableViewHolder) {
            ((ActionableViewHolder) holder).bind(item, sendingIds.contains(item.id));
        } else if (holder instanceof QuestionViewHolder) {
            ((QuestionViewHolder) holder).bind(item, sendingIds.contains(item.id));
        } else {
            ((PillViewHolder) holder).bind(item);
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class ActionableViewHolder extends RecyclerView.ViewHolder {
        final TextView tvContact, tvStatus;
        final EditText etText;
        final Button btnSend, btnCancel;

        ActionableViewHolder(View itemView) {
            super(itemView);
            tvContact = itemView.findViewById(R.id.tv_draft_contact);
            tvStatus  = itemView.findViewById(R.id.tv_draft_status);
            etText    = itemView.findViewById(R.id.et_draft_text);
            btnSend   = itemView.findViewById(R.id.btn_send_draft);
            btnCancel = itemView.findViewById(R.id.btn_cancel_draft);
        }

        void bind(LinkedinNotificationEntity draft, boolean sending) {
            String contact = draft.contactName != null && !draft.contactName.isEmpty()
                ? draft.contactName : itemView.getContext().getString(R.string.notification_unknown_contact);
            tvContact.setText(contact);
            etText.setText(draft.replyText);

            tvStatus.setText(sending
                ? itemView.getContext().getString(R.string.notification_sending)
                : (draft.confident ? "" : itemView.getContext().getString(R.string.notification_low_confidence)));
            btnSend.setEnabled(!sending);
            btnSend.setText(sending ? R.string.notification_sending : R.string.notification_send);
            btnCancel.setEnabled(!sending);

            btnSend.setOnClickListener(v -> {
                if (listener != null) listener.onSend(draft, etText.getText().toString());
            });
            btnCancel.setOnClickListener(v -> {
                if (listener != null) listener.onCancel(draft);
            });
        }
    }

    class QuestionViewHolder extends RecyclerView.ViewHolder {
        final TextView tvContact, tvInterpretation, tvStatus;
        final EditText etAnswer;
        final Button btnAnswer;

        QuestionViewHolder(View itemView) {
            super(itemView);
            tvContact = itemView.findViewById(R.id.tv_question_contact);
            tvInterpretation = itemView.findViewById(R.id.tv_question_interpretation);
            tvStatus = itemView.findViewById(R.id.tv_question_status);
            etAnswer = itemView.findViewById(R.id.et_question_answer);
            btnAnswer = itemView.findViewById(R.id.btn_answer_question);
        }

        void bind(LinkedinNotificationEntity question, boolean sending) {
            String contact = question.contactName != null && !question.contactName.isEmpty()
                ? question.contactName : itemView.getContext().getString(R.string.notification_unknown_contact);
            tvContact.setText(contact);
            tvInterpretation.setText(question.interpretation);
            // Unlike ActionableViewHolder's etText (restored from the server-drafted replyText), there's
            // no server-side answer to restore here — always start blank, same as a fresh RecyclerView
            // ViewHolder recycled from a different row would otherwise show that other row's stale text.
            etAnswer.setText("");

            tvStatus.setText(sending ? itemView.getContext().getString(R.string.notification_sending) : "");
            btnAnswer.setEnabled(!sending);
            btnAnswer.setText(sending ? R.string.notification_sending : R.string.notification_answer);

            btnAnswer.setOnClickListener(v -> {
                String answer = etAnswer.getText().toString().trim();
                if (answer.isEmpty() || listener == null) return;
                listener.onAnswer(question, answer);
            });
        }
    }

    class PillViewHolder extends RecyclerView.ViewHolder {
        final FlexboxLayout flHeader;
        final TextView tvText, tvTime;

        PillViewHolder(View itemView) {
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
                : (n.cancelled
                    ? makePill(ctx, ctx.getString(R.string.linkedin_notification_cancelled), CANCELLED_BG, Color.WHITE)
                    : makePill(ctx, ctx.getString(R.string.linkedin_notification_pending), PENDING_BG, PENDING_TEXT));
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
