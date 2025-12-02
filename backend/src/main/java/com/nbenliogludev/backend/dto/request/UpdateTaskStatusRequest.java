package com.nbenliogludev.backend.dto.request;

import com.nbenliogludev.backend.enums.TaskStatus;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class UpdateTaskStatusRequest {

    @NotNull
    private TaskStatus status;
}
