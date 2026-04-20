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

    @Column(nullable = false)
    private String layer; // raw, curated, serving

    @Column(nullable = false)
    private String source;

    private String sourceUri;
    
    @Column(nullable = false)
    private String uri;

    @Column(nullable = false)
    private String format; // jsonl, parquet, csv

    private Integer rowCount;
    private String checksum;

    @Column(nullable = false)
    private String ingestionVersion;

    private OffsetDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = OffsetDateTime.now();
    }
}
