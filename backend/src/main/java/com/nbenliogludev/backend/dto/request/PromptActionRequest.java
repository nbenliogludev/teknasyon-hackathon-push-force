package com.nbenliogludev.backend.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * /api/v1/prompt/act isteği için DTO.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PromptActionRequest {

    @NotBlank(message = "prompt boş olamaz")
    private String prompt;
}
