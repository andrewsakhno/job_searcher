package com.jobsearcher.manager;

import com.jobsearcher.model.Note;
import com.jobsearcher.repository.NoteRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@Transactional
public class NoteManager {

    private final NoteRepository repository;

    public NoteManager(NoteRepository repository) {
        this.repository = repository;
    }

    public List<Note> findAllByOrderByCreatedAtDesc() {
        return repository.findAllByOrderByCreatedAtDesc();
    }

    public Note save(Note note) {
        return repository.save(note);
    }

    public Optional<Note> findById(Long id) {
        return repository.findById(id);
    }

    public Optional<Note> findByAndroidId(String androidId) {
        return repository.findByAndroidId(androidId);
    }

    public boolean existsById(Long id) {
        return repository.existsById(id);
    }

    public void deleteById(Long id) {
        repository.deleteById(id);
    }
}
