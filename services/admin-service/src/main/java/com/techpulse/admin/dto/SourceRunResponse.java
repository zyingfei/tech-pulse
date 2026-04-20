package com.techpulse.admin.dto;

import lombok.Builder;
import lombok.Data;
import java.time.OffsetDateTime;

@Data
@Builder
public class SourceRunResponse {
    private String sourceRunId;
    private String status;
    private OffsetDateTime startedAt;
    private String source;
}
