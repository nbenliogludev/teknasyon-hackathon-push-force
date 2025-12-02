package com.nbenliogludev.backend.service.impl;

import com.nbenliogludev.backend.entity.Task;
import com.nbenliogludev.backend.enums.TaskStatus;
import com.nbenliogludev.backend.repository.TaskRepository;
import com.nbenliogludev.backend.service.TaskService;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class TaskServiceImpl implements TaskService {

    private final TaskRepository repo;

    public TaskServiceImpl(TaskRepository repo) {
        this.repo = repo;
    }

    @Override
    public Task create(String description, LocalDateTime startDate, LocalDateTime endDate) {
        Task t = new Task();
        t.setDescription(description);
        t.setStartDate(startDate);
        t.setEndDate(endDate);
        // ensure default if you added NOT_STARTED as default
        if (t.getStatus() == null) t.setStatus(TaskStatus.NOT_STARTED);
        return repo.save(t);
    }

    @Override
    public Optional<Task> get(Long id) { return repo.findById(id); }

    @Override
    public List<Task> list() { return repo.findAll(); }

    @Override
    public List<Task> listBetween(LocalDateTime startInclusive, LocalDateTime endExclusive) {
        // implement in your repo (e.g., findAllByStartDateBetweenOrEndDateBetween...)
        // placeholder:
        return repo.findAll();
    }

    @Transactional
    @Override
    public Task updateStatus(Long id, TaskStatus status, boolean autoTimestamps) {
        Task t = repo.findById(id).orElseThrow(() -> new EntityNotFoundException("Task not found: " + id));
        t.setStatus(status);

        if (autoTimestamps) {
            LocalDateTime now = LocalDateTime.now();
            switch (status) {
                case IN_PROGRESS -> {
                    if (t.getStartDate() == null) t.setStartDate(now);
                    // don't touch endDate here
                }
                case DONE -> {
                    if (t.getEndDate() == null) t.setEndDate(now);
                    // keep startDate as-is (might be null if instantly done)
                }
                case NOT_STARTED, CANCELED -> {
                    // no automatic changes (avoid data loss)
                }
            }
        }

        return repo.save(t);
    }
}
