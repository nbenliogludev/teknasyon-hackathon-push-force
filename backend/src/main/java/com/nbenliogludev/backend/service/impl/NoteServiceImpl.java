package com.nbenliogludev.backend.service.impl;

import com.nbenliogludev.backend.entity.Note;
import com.nbenliogludev.backend.repository.NoteRepository;
import com.nbenliogludev.backend.service.NoteService;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * @author nbenliogludev
 */
@Service
public class NoteServiceImpl implements NoteService {

    private final NoteRepository repo;

    public NoteServiceImpl(NoteRepository repo) {
        this.repo = repo;
    }

    @Override
    public Note create(String content) {
        Note n = new Note();
        n.setContent(content);
        return repo.save(n);
    }

    @Override
    public List<Note> listByDate(LocalDate startInclusive, LocalDate endExclusive) {
        if (startInclusive == null || endExclusive == null) {
            return repo.findAll();
        }
        LocalDateTime start = startInclusive.atStartOfDay();
        LocalDateTime end   = endExclusive.atStartOfDay(); // end-exclusive
        return repo.findByCreatedAtGreaterThanEqualAndCreatedAtLessThan(start, end);
    }

    @Override
    public List<Note> getByContent(String content) {
        if (!StringUtils.hasText(content)) {
            return List.of();
        }
        return repo.findByContentContainingIgnoreCase(content.trim());
    }
}
