package com.techpulse.admin.model;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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

    @Column(nullable = false)
    private String notes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SourceRunStatus status;

    private OffsetDateTime startedAt;
    private OffsetDateTime completedAt;
}
