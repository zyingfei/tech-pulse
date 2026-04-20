package com.techpulse.admin.dto;

import jakarta.validation.constraints.NotBlank;
import java.time.OffsetDateTime;

public class SourceRunRequest {
    @NotBlank private String source;

    @NotBlank private String ingestionVersion;

    private OffsetDateTime startedAt;
    private String notes;

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getIngestionVersion() {
        return ingestionVersion;
    }

    public void setIngestionVersion(String ingestionVersion) {
        this.ingestionVersion = ingestionVersion;
    }

    public OffsetDateTime getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(OffsetDateTime startedAt) {
        this.startedAt = startedAt;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }
}
