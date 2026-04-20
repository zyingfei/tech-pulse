package com.techpulse.admin.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.OffsetDateTime;

@Entity
@Table(name = "entity_snapshot")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EntitySnapshot {
    @Id
    private String version;

    private String snapshotUrl;
    private Integer entityCount;
    private String sourceRunId;

    @Column(nullable = false)
    private String status; // STAGED, ACTIVE, SUPERSEDED

    private OffsetDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = OffsetDateTime.now();
    }
}
