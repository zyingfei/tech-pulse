package com.techpulse.admin.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import java.time.OffsetDateTime;

@Data
public class SourceRunRequest {
    @NotBlank
    private String source;
    @NotBlank
    private String ingestionVersion;
    private OffsetDateTime startedAt;
    private String notes;
}
