package com.jobsearcher.repository;

import com.jobsearcher.model.Note;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface NoteRepository extends JpaRepository<Note, Long> {
    List<Note> findAllByOrderByCreatedAtDesc();
    Optional<Note> findByAndroidId(String androidId);
}
