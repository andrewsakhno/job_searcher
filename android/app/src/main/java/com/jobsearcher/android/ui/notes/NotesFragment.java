package com.jobsearcher.android.ui.notes;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.NoteEntity;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class NotesFragment extends Fragment implements NoteAdapter.NoteListener {

    private NoteAdapter adapter;
    private AppDatabase db;
    private ExecutorService dbExecutor;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_notes, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        db = AppDatabase.get(requireContext());
        dbExecutor = Executors.newSingleThreadExecutor();

        adapter = new NoteAdapter();
        adapter.setListener(this);

        RecyclerView rv = view.findViewById(R.id.rv_notes);
        rv.setLayoutManager(new LinearLayoutManager(requireContext()));
        rv.setAdapter(adapter);

        db.noteDao().allActiveLive().observe(getViewLifecycleOwner(),
            notes -> adapter.setItems(notes));

        FloatingActionButton fab = view.findViewById(R.id.fab_add_note);
        fab.setOnClickListener(v -> addNote());
    }

    private void addNote() {
        dbExecutor.execute(() -> {
            NoteEntity note = new NoteEntity();
            note.androidId = UUID.randomUUID().toString();
            note.text = "";
            // UTC — the webapp's "newer wins" merge for note edits (SyncService#applyNoteChanges)
            // compares this against its own UTC-based LocalDateTime.now() as a naive value with no
            // zone info, so a device-local timestamp here would carry a permanent offset equal to
            // the phone's UTC delta.
            String now = LocalDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            note.createdAt = now;
            note.updatedAt = now;
            note.pendingUpsert = true;
            note.pendingDelete = false;
            db.noteDao().insert(note);
        });
    }

    @Override
    public void onSave(NoteEntity note, String text) {
        dbExecutor.execute(() -> {
            note.text = text;
            // UTC — see addNote() above for why this must match the server's clock.
            note.updatedAt = LocalDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            note.pendingUpsert = true;
            db.noteDao().update(note);
        });
    }

    @Override
    public void onDelete(NoteEntity note) {
        dbExecutor.execute(() -> {
            if (note.webappId != null) {
                note.pendingDelete = true;
                note.pendingUpsert = false;
                db.noteDao().update(note);
            } else {
                db.noteDao().deleteByLocalId(note.localId);
            }
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        dbExecutor.shutdownNow();
    }
}
