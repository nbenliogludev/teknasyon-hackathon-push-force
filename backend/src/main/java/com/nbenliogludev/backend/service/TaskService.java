package com.nbenliogludev.backend.service;

import com.nbenliogludev.backend.entity.Task;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * @author nbenliogludev
 */
public interface TaskService {
    Task create(String description, LocalDateTime startDate, LocalDateTime endDate);
    Optional<Task> get(Long id);
    List<Task> list();
    List<Task> listBetween(LocalDateTime startInclusive, LocalDateTime endExclusive);
    Task updateStatus(Long id, com.nbenliogludev.backend.enums.TaskStatus status, boolean autoTimestamps);
}