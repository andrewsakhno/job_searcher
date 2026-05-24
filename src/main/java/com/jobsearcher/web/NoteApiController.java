package com.jobsearcher.web;

import com.jobsearcher.model.Note;
import com.jobsearcher.repository.NoteRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/notes")
public class NoteApiController {

    private final NoteRepository noteRepository;

    public NoteApiController(NoteRepository noteRepository) {
        this.noteRepository = noteRepository;
    }

    @GetMapping
    public List<Note> getNotes() {
        return noteRepository.findAllByOrderByCreatedAtDesc();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Note createNote(@RequestBody Map<String, Object> body) {
        Note note = new Note();
        note.setText((String) body.getOrDefault("text", ""));
        if (body.get("width") != null) note.setWidth(((Number) body.get("width")).intValue());
        if (body.get("height") != null) note.setHeight(((Number) body.get("height")).intValue());
        note.setCreatedAt(LocalDateTime.now());
        return noteRepository.save(note);
    }

    @PutMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateNote(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Note note = noteRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (body.containsKey("text")) note.setText((String) body.get("text"));
        if (body.get("width") != null) note.setWidth(((Number) body.get("width")).intValue());
        if (body.get("height") != null) note.setHeight(((Number) body.get("height")).intValue());
        noteRepository.save(note);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteNote(@PathVariable Long id) {
        if (!noteRepository.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        noteRepository.deleteById(id);
    }
}
