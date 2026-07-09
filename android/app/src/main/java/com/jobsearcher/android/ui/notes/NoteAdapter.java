package com.jobsearcher.android.ui.notes;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.jobsearcher.android.R;
import com.jobsearcher.android.db.entity.NoteEntity;

import java.util.ArrayList;
import java.util.List;

public class NoteAdapter extends RecyclerView.Adapter<NoteAdapter.NoteViewHolder> {

    public interface NoteListener {
        void onSave(NoteEntity note, String text);
        void onDelete(NoteEntity note);
    }

    private List<NoteEntity> items = new ArrayList<>();
    private NoteListener listener;

    public void setItems(List<NoteEntity> items) {
        this.items = items != null ? items : new ArrayList<>();
        notifyDataSetChanged();
    }

    public void setListener(NoteListener listener) {
        this.listener = listener;
    }

    @NonNull
    @Override
    public NoteViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_note, parent, false);
        return new NoteViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull NoteViewHolder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class NoteViewHolder extends RecyclerView.ViewHolder {
        EditText etText;
        ImageButton btnSave, btnDelete;

        NoteViewHolder(View itemView) {
            super(itemView);
            etText    = itemView.findViewById(R.id.et_note_text);
            btnSave   = itemView.findViewById(R.id.btn_save_note);
            btnDelete = itemView.findViewById(R.id.btn_delete_note);
        }

        void bind(NoteEntity note) {
            etText.setText(note.text);

            btnSave.setOnClickListener(v -> {
                if (listener != null) listener.onSave(note, etText.getText().toString());
            });

            btnDelete.setOnClickListener(v -> {
                if (listener != null) listener.onDelete(note);
            });
        }
    }
}
