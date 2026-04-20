package com.techpulse.admin.dto;

import com.techpulse.admin.model.ArtifactFormat;
import com.techpulse.admin.model.ArtifactLayer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public class ArtifactRequest {
    @NotBlank private String sourceRunId;

    @NotNull private ArtifactLayer layer;

    @NotBlank private String source;

    private String sourceUri;

    @NotBlank private String uri;

    @NotNull private ArtifactFormat format;

    private Long rowCount;
    private String checksum;

    @NotBlank private String ingestionVersion;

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
}
