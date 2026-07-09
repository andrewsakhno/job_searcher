package com.jobsearcher.web;

import com.jobsearcher.manager.NoteManager;
import com.jobsearcher.model.Note;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/notes")
public class NoteApiController {

    private final NoteManager noteManager;

    public NoteApiController(NoteManager noteManager) {
        this.noteManager = noteManager;
    }

    @GetMapping
    public List<Note> getNotes() {
        return noteManager.findAllByOrderByCreatedAtDesc();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Note createNote(@RequestBody Map<String, Object> body) {
        Note note = new Note();
        note.setText((String) body.getOrDefault("text", ""));
        if (body.get("width") != null) note.setWidth(((Number) body.get("width")).intValue());
        if (body.get("height") != null) note.setHeight(((Number) body.get("height")).intValue());
        LocalDateTime now = LocalDateTime.now();
        note.setCreatedAt(now);
        note.setUpdatedAt(now);
        return noteManager.save(note);
    }

    @PutMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateNote(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Note note = noteManager.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (body.containsKey("text")) note.setText((String) body.get("text"));
        if (body.get("width") != null) note.setWidth(((Number) body.get("width")).intValue());
        if (body.get("height") != null) note.setHeight(((Number) body.get("height")).intValue());
        note.setUpdatedAt(LocalDateTime.now());
        noteManager.save(note);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteNote(@PathVariable Long id) {
        if (!noteManager.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        noteManager.deleteById(id);
    }
}
