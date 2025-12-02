package com.nbenliogludev.backend.repository;

import com.nbenliogludev.backend.entity.Task;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

/**
 * @author nbenliogludev
 */
public interface TaskRepository extends JpaRepository<Task, Long> {
    List<Task> findByStartDateGreaterThanEqualAndEndDateLessThan(
            LocalDateTime startInclusive, LocalDateTime endExclusive
    );
}
