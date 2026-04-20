package com.techpulse.admin.model;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "source_run")
public class SourceRun {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String sourceRunId;

    @Column(nullable = false)
    private String source;

    @Column(nullable = false)
    private String ingestionVersion;

    @Column(nullable = false)
    private String notes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SourceRunStatus status;

    private OffsetDateTime startedAt;
    private OffsetDateTime completedAt;

    // Pipeline control plane columns (V2 migration)
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private PipelineRunSpec runSpec;

    private String specHash;
    private String preset;
    private String jobName;

    public SourceRun() {}

    private SourceRun(Builder builder) {
        this.source = builder.source;
        this.ingestionVersion = builder.ingestionVersion;
        this.notes = builder.notes;
        this.status = builder.status;
        this.startedAt = builder.startedAt;
        this.completedAt = builder.completedAt;
        this.runSpec = builder.runSpec;
        this.specHash = builder.specHash;
        this.preset = builder.preset;
        this.jobName = builder.jobName;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getSourceRunId() {
        return sourceRunId;
    }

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

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public SourceRunStatus getStatus() {
        return status;
    }

    public void setStatus(SourceRunStatus status) {
        this.status = status;
    }

    public OffsetDateTime getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(OffsetDateTime startedAt) {
        this.startedAt = startedAt;
    }

    public OffsetDateTime getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(OffsetDateTime completedAt) {
        this.completedAt = completedAt;
    }

    public PipelineRunSpec getRunSpec() {
        return runSpec;
    }

    public void setRunSpec(PipelineRunSpec runSpec) {
        this.runSpec = runSpec;
    }

    public String getSpecHash() {
        return specHash;
    }

    public void setSpecHash(String specHash) {
        this.specHash = specHash;
    }

    public String getPreset() {
        return preset;
    }

    public void setPreset(String preset) {
        this.preset = preset;
    }

    public String getJobName() {
        return jobName;
    }

    public void setJobName(String jobName) {
        this.jobName = jobName;
    }

    public static final class Builder {
        private String source;
        private String ingestionVersion;
        private String notes;
        private SourceRunStatus status;
        private OffsetDateTime startedAt;
        private OffsetDateTime completedAt;
        private PipelineRunSpec runSpec;
        private String specHash;
        private String preset;
        private String jobName;

        public Builder source(String source) {
            this.source = source;
            return this;
        }

        public Builder ingestionVersion(String ingestionVersion) {
            this.ingestionVersion = ingestionVersion;
            return this;
        }

        public Builder notes(String notes) {
            this.notes = notes;
            return this;
        }

        public Builder status(SourceRunStatus status) {
            this.status = status;
            return this;
        }

        public Builder startedAt(OffsetDateTime startedAt) {
            this.startedAt = startedAt;
            return this;
        }

        public Builder completedAt(OffsetDateTime completedAt) {
            this.completedAt = completedAt;
            return this;
        }

        public Builder runSpec(PipelineRunSpec runSpec) {
            this.runSpec = runSpec;
            return this;
        }

        public Builder specHash(String specHash) {
            this.specHash = specHash;
            return this;
        }

        public Builder preset(String preset) {
            this.preset = preset;
            return this;
        }

        public Builder jobName(String jobName) {
            this.jobName = jobName;
            return this;
        }

        public SourceRun build() {
            return new SourceRun(this);
        }
    }
}
