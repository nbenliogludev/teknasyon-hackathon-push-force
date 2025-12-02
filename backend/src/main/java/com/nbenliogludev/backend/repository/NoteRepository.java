package com.nbenliogludev.backend.repository;

import com.nbenliogludev.backend.entity.Note;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface NoteRepository extends JpaRepository<Note, Long> {

    List<Note> findByCreatedAtGreaterThanEqualAndCreatedAtLessThan(
            LocalDateTime startInclusive, LocalDateTime endExclusive
    );

    List<Note> findByContentContainingIgnoreCase(String content);
}
