package com.techpulse.admin.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.OffsetDateTime;

@Entity
@Table(name = "artifact")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Artifact {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String artifactId;

    @Column(nullable = false)
    private String sourceRunId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ArtifactLayer layer; // raw, curated, serving

    @Column(nullable = false)
    private String source;

    private String sourceUri;
    
    @Column(nullable = false)
    private String uri;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ArtifactFormat format; // jsonl, parquet, csv

    private Long rowCount;
    private String checksum;

    @Column(nullable = false)
    private String ingestionVersion;

    private OffsetDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = OffsetDateTime.now();
    }
}
