package com.techpulse.admin.dto;

import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class SourceRunResponse {
    private String sourceRunId;
    private String status;
    private OffsetDateTime startedAt;
    private String source;
}
