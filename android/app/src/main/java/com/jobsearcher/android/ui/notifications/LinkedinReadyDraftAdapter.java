package com.jobsearcher.android.ui.notifications;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.jobsearcher.android.R;
import com.jobsearcher.android.db.entity.LinkedinReadyDraftEntity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One row per {@link LinkedinReadyDraftEntity} — editable draft text (the candidate may tweak it
 * before sending) plus a "Send" button. There is no separate open/edit step: unlike a list you tap
 * into, every row is already showing its full editable text, same inline-edit shape as
 * {@code NoteAdapter} — tapping Send just submits whatever's currently in the box.
 */
public class LinkedinReadyDraftAdapter extends RecyclerView.Adapter<LinkedinReadyDraftAdapter.DraftViewHolder> {

    public interface DraftListener {
        void onSend(LinkedinReadyDraftEntity draft, String editedText);
    }

    private List<LinkedinReadyDraftEntity> items = new ArrayList<>();
    private final Set<Long> sendingIds = new HashSet<>();
    private DraftListener listener;
    private Long scrollToId;

    public void setItems(List<LinkedinReadyDraftEntity> items) {
        this.items = items != null ? items : new ArrayList<>();
        notifyDataSetChanged();
    }

    public void setListener(DraftListener listener) {
        this.listener = listener;
    }

    /** Marks a row "Sending…" right after the approve-send call succeeds — cleared automatically once the row disappears from a later sync (it's no longer in the not-yet-sent list) or on failure. */
    public void setSending(long draftId, boolean sending) {
        if (sending) sendingIds.add(draftId); else sendingIds.remove(draftId);
        notifyDataSetChanged();
    }

    /** The draft id to scroll to once its row exists — set from a notification-tap deep link, consumed on the next bind. */
    public void requestScrollTo(long draftId) {
        this.scrollToId = draftId;
    }

    public int positionOf(long draftId) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id == draftId) return i;
        }
        return -1;
    }

    public Long consumePendingScrollPosition() {
        if (scrollToId == null) return null;
        int position = positionOf(scrollToId);
        scrollToId = null;
        return position >= 0 ? (long) position : null;
    }

    @NonNull
    @Override
    public DraftViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_linkedin_ready_draft, parent, false);
        return new DraftViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull DraftViewHolder holder, int position) {
        holder.bind(items.get(position), sendingIds.contains(items.get(position).id));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class DraftViewHolder extends RecyclerView.ViewHolder {
        TextView tvContact, tvStatus;
        EditText etText;
        Button btnSend;

        DraftViewHolder(View itemView) {
            super(itemView);
            tvContact = itemView.findViewById(R.id.tv_draft_contact);
            tvStatus  = itemView.findViewById(R.id.tv_draft_status);
            etText    = itemView.findViewById(R.id.et_draft_text);
            btnSend   = itemView.findViewById(R.id.btn_send_draft);
        }

        void bind(LinkedinReadyDraftEntity draft, boolean sending) {
            String contact = draft.contactName != null && !draft.contactName.isEmpty()
                ? draft.contactName : itemView.getContext().getString(R.string.notification_unknown_contact);
            tvContact.setText(contact);
            etText.setText(draft.replyText);

            boolean approved = draft.approvedForSend || sending;
            tvStatus.setText(approved
                ? itemView.getContext().getString(R.string.notification_sending)
                : (draft.confident ? "" : itemView.getContext().getString(R.string.notification_low_confidence)));
            btnSend.setEnabled(!approved);
            btnSend.setText(approved ? R.string.notification_sending : R.string.notification_send);

            btnSend.setOnClickListener(v -> {
                if (listener != null) listener.onSend(draft, etText.getText().toString());
            });
        }
    }
}
