package com.techpulse.admin.dto;

import lombok.Data;
import java.time.OffsetDateTime;

@Data
public class SourceRunRequest {
    private String source;
    private String ingestionVersion;
    private OffsetDateTime startedAt;
    private String notes;
}
