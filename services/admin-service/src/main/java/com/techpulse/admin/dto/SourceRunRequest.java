package com.techpulse.admin.dto;

import jakarta.validation.constraints.NotBlank;
import java.time.OffsetDateTime;
import lombok.Data;

@Data
public class SourceRunRequest {
    @NotBlank private String source;
    @NotBlank private String ingestionVersion;
    private OffsetDateTime startedAt;
    private String notes;
}
