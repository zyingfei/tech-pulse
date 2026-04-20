package com.techpulse.admin.controller;

import com.techpulse.admin.dto.ArtifactRequest;
import com.techpulse.admin.dto.SourceRunRequest;
import com.techpulse.admin.dto.SourceRunResponse;
import com.techpulse.admin.model.Artifact;
import com.techpulse.admin.model.SourceRun;
import com.techpulse.admin.model.SourceRunStatus;
import com.techpulse.admin.repository.ArtifactRepository;
import com.techpulse.admin.repository.SourceRunRepository;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/admin")
public class AdminController {

    private final SourceRunRepository sourceRunRepository;
    private final ArtifactRepository artifactRepository;

    public AdminController(
            SourceRunRepository sourceRunRepository, ArtifactRepository artifactRepository) {
        this.sourceRunRepository = sourceRunRepository;
        this.artifactRepository = artifactRepository;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP", "service", "admin-service");
    }

    @PostMapping("/source-runs")
    public ResponseEntity<SourceRunResponse> registerSourceRun(
            @Valid @RequestBody SourceRunRequest request) {
        SourceRun run =
                SourceRun.builder()
                        .source(request.getSource())
                        .ingestionVersion(request.getIngestionVersion())
                        .startedAt(
                                request.getStartedAt() != null
                                        ? request.getStartedAt()
                                        : OffsetDateTime.now())
                        .notes(request.getNotes())
                        .status(SourceRunStatus.REGISTERED)
                        .build();

        SourceRun saved = sourceRunRepository.save(run);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(
                        SourceRunResponse.builder()
                                .sourceRunId(saved.getSourceRunId())
                                .status(saved.getStatus().name())
                                .startedAt(saved.getStartedAt())
                                .source(saved.getSource())
                                .build());
    }

    @GetMapping("/source-runs/{id}")
    public ResponseEntity<SourceRunResponse> getSourceRun(@PathVariable String id) {
        return sourceRunRepository
                .findById(id)
                .map(
                        run ->
                                SourceRunResponse.builder()
                                        .sourceRunId(run.getSourceRunId())
                                        .status(run.getStatus().name())
                                        .startedAt(run.getStartedAt())
                                        .source(run.getSource())
                                        .build())
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/artifacts")
    public ResponseEntity<Map<String, String>> registerArtifact(
            @Valid @RequestBody ArtifactRequest request) {
        Artifact artifact =
                Artifact.builder()
                        .sourceRunId(request.getSourceRunId())
                        .layer(request.getLayer())
                        .source(request.getSource())
                        .sourceUri(request.getSourceUri())
                        .uri(request.getUri())
                        .format(request.getFormat())
                        .rowCount(request.getRowCount())
                        .checksum(request.getChecksum())
                        .ingestionVersion(request.getIngestionVersion())
                        .build();

        Artifact saved = artifactRepository.save(artifact);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of("artifactId", saved.getArtifactId()));
    }

    @GetMapping("/source-runs/{id}/artifacts")
    public ResponseEntity<List<Artifact>> listSourceRunArtifacts(@PathVariable String id) {
        List<Artifact> artifacts = artifactRepository.findBySourceRunId(id);
        return ResponseEntity.ok(artifacts);
    }
}
