package com.techpulse.admin.model;

import jakarta.persistence.*;
import java.time.OffsetDateTime;

@Entity
@Table(name = "entity_snapshot")
public class EntitySnapshot {
    @Id private String version;

    private String snapshotUrl;
    private Integer entityCount;
    private String sourceRunId;

    @Column(nullable = false)
    private String status;

    private OffsetDateTime createdAt;

    public EntitySnapshot() {}

    private EntitySnapshot(Builder builder) {
        this.version = builder.version;
        this.snapshotUrl = builder.snapshotUrl;
        this.entityCount = builder.entityCount;
        this.sourceRunId = builder.sourceRunId;
        this.status = builder.status;
    }

    @PrePersist
    protected void onCreate() {
        createdAt = OffsetDateTime.now();
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getSnapshotUrl() {
        return snapshotUrl;
    }

    public void setSnapshotUrl(String snapshotUrl) {
        this.snapshotUrl = snapshotUrl;
    }

    public Integer getEntityCount() {
        return entityCount;
    }

    public void setEntityCount(Integer entityCount) {
        this.entityCount = entityCount;
    }

    public String getSourceRunId() {
        return sourceRunId;
    }

    public void setSourceRunId(String sourceRunId) {
        this.sourceRunId = sourceRunId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public static final class Builder {
        private String version;
        private String snapshotUrl;
        private Integer entityCount;
        private String sourceRunId;
        private String status;

        public Builder version(String version) {
            this.version = version;
            return this;
        }

        public Builder snapshotUrl(String snapshotUrl) {
            this.snapshotUrl = snapshotUrl;
            return this;
        }

        public Builder entityCount(Integer entityCount) {
            this.entityCount = entityCount;
            return this;
        }

        public Builder sourceRunId(String sourceRunId) {
            this.sourceRunId = sourceRunId;
            return this;
        }

        public Builder status(String status) {
            this.status = status;
            return this;
        }

        public EntitySnapshot build() {
            return new EntitySnapshot(this);
        }
    }
}
