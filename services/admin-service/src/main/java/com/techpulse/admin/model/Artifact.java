package com.techpulse.admin.model;

import jakarta.persistence.*;
import java.time.OffsetDateTime;

@Entity
@Table(name = "artifact")
public class Artifact {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String artifactId;

    @Column(nullable = false)
    private String sourceRunId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ArtifactLayer layer;

    @Column(nullable = false)
    private String source;

    private String sourceUri;

    @Column(nullable = false)
    private String uri;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ArtifactFormat format;

    private Long rowCount;
    private String checksum;

    @Column(nullable = false)
    private String ingestionVersion;

    private OffsetDateTime createdAt;

    public Artifact() {}

    private Artifact(Builder builder) {
        this.sourceRunId = builder.sourceRunId;
        this.layer = builder.layer;
        this.source = builder.source;
        this.sourceUri = builder.sourceUri;
        this.uri = builder.uri;
        this.format = builder.format;
        this.rowCount = builder.rowCount;
        this.checksum = builder.checksum;
        this.ingestionVersion = builder.ingestionVersion;
    }

    @PrePersist
    protected void onCreate() {
        createdAt = OffsetDateTime.now();
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getArtifactId() {
        return artifactId;
    }

    public String getSourceRunId() {
        return sourceRunId;
    }

    public void setSourceRunId(String sourceRunId) {
        this.sourceRunId = sourceRunId;
    }

    public ArtifactLayer getLayer() {
        return layer;
    }

    public void setLayer(ArtifactLayer layer) {
        this.layer = layer;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getSourceUri() {
        return sourceUri;
    }

    public void setSourceUri(String sourceUri) {
        this.sourceUri = sourceUri;
    }

    public String getUri() {
        return uri;
    }

    public void setUri(String uri) {
        this.uri = uri;
    }

    public ArtifactFormat getFormat() {
        return format;
    }

    public void setFormat(ArtifactFormat format) {
        this.format = format;
    }

    public Long getRowCount() {
        return rowCount;
    }

    public void setRowCount(Long rowCount) {
        this.rowCount = rowCount;
    }

    public String getChecksum() {
        return checksum;
    }

    public void setChecksum(String checksum) {
        this.checksum = checksum;
    }

    public String getIngestionVersion() {
        return ingestionVersion;
    }

    public void setIngestionVersion(String ingestionVersion) {
        this.ingestionVersion = ingestionVersion;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public static final class Builder {
        private String sourceRunId;
        private ArtifactLayer layer;
        private String source;
        private String sourceUri;
        private String uri;
        private ArtifactFormat format;
        private Long rowCount;
        private String checksum;
        private String ingestionVersion;

        public Builder sourceRunId(String sourceRunId) {
            this.sourceRunId = sourceRunId;
            return this;
        }

        public Builder layer(ArtifactLayer layer) {
            this.layer = layer;
            return this;
        }

        public Builder source(String source) {
            this.source = source;
            return this;
        }

        public Builder sourceUri(String sourceUri) {
            this.sourceUri = sourceUri;
            return this;
        }

        public Builder uri(String uri) {
            this.uri = uri;
            return this;
        }

        public Builder format(ArtifactFormat format) {
            this.format = format;
            return this;
        }

        public Builder rowCount(Long rowCount) {
            this.rowCount = rowCount;
            return this;
        }

        public Builder checksum(String checksum) {
            this.checksum = checksum;
            return this;
        }

        public Builder ingestionVersion(String ingestionVersion) {
            this.ingestionVersion = ingestionVersion;
            return this;
        }

        public Artifact build() {
            return new Artifact(this);
        }
    }
}
