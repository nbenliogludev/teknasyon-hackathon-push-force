package com.nbenliogludev.backend.service;

import com.nbenliogludev.backend.entity.Note;

import java.time.LocalDate;
import java.util.List;

/**
 * @author nbenliogludev
 */
public interface NoteService {
    Note create(String content);

    List<Note> listByDate(LocalDate startInclusive, LocalDate endExclusive);

    List<Note> getByContent(String content);
}
