package com.techpulse.admin.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.OffsetDateTime;

@Entity
@Table(name = "source_run")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SourceRun {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String sourceRunId;

    @Column(nullable = false)
    private String source;

    @Column(nullable = false)
    private String ingestionVersion;

    private String notes;

    @Column(nullable = false)
    private String status;

    private OffsetDateTime startedAt;
    private OffsetDateTime completedAt;
}
