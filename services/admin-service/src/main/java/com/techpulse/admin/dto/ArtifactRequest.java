package com.techpulse.admin.dto;

import com.techpulse.admin.model.ArtifactFormat;
import com.techpulse.admin.model.ArtifactLayer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class ArtifactRequest {
    @NotBlank
    private String sourceRunId;
    
    @NotNull
    private ArtifactLayer layer;
    
    @NotBlank
    private String source;
    
    private String sourceUri;
    
    @NotBlank
    private String uri;
    
    @NotNull
    private ArtifactFormat format;
    
    private Long rowCount;
    private String checksum;
    
    @NotBlank
    private String ingestionVersion;
}
