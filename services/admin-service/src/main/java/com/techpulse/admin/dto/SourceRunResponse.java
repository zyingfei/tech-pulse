package com.techpulse.admin.dto;

import java.time.OffsetDateTime;

public class SourceRunResponse {
    private String sourceRunId;
    private String status;
    private OffsetDateTime startedAt;
    private String source;

    private SourceRunResponse() {}

    public String getSourceRunId() {
        return sourceRunId;
    }

    public String getStatus() {
        return status;
    }

    public OffsetDateTime getStartedAt() {
        return startedAt;
    }

    public String getSource() {
        return source;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final SourceRunResponse instance = new SourceRunResponse();

        public Builder sourceRunId(String sourceRunId) {
            instance.sourceRunId = sourceRunId;
            return this;
        }

        public Builder status(String status) {
            instance.status = status;
            return this;
        }

        public Builder startedAt(OffsetDateTime startedAt) {
            instance.startedAt = startedAt;
            return this;
        }

        public Builder source(String source) {
            instance.source = source;
            return this;
        }

        public SourceRunResponse build() {
            return instance;
        }
    }
}
