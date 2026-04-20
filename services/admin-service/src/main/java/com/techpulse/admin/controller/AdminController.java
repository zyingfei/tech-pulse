package com.techpulse.admin.controller;

import com.techpulse.admin.dto.SourceRunRequest;
import com.techpulse.admin.dto.SourceRunResponse;
import com.techpulse.admin.model.SourceRun;
import com.techpulse.admin.repository.SourceRunRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/internal/admin")
@RequiredArgsConstructor
public class AdminController {

    private final SourceRunRepository sourceRunRepository;

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP", "service", "admin-service");
    }

    @PostMapping("/source-runs")
    public ResponseEntity<SourceRunResponse> registerSourceRun(@RequestBody SourceRunRequest request) {
        SourceRun run = SourceRun.builder()
                .source(request.getSource())
                .ingestionVersion(request.getIngestionVersion())
                .startedAt(request.getStartedAt())
                .notes(request.getNotes())
                .status("REGISTERED")
                .build();
        
        SourceRun saved = sourceRunRepository.save(run);
        
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(SourceRunResponse.builder()
                        .sourceRunId(saved.getSourceRunId())
                        .status(saved.getStatus())
                        .startedAt(saved.getStartedAt())
                        .source(saved.getSource())
                        .build());
    }

    @GetMapping("/source-runs/{id}")
    public ResponseEntity<SourceRunResponse> getSourceRun(@PathVariable String id) {
        return sourceRunRepository.findById(id)
                .map(run -> SourceRunResponse.builder()
                        .sourceRunId(run.getSourceRunId())
                        .status(run.getStatus())
                        .startedAt(run.getStartedAt())
                        .source(run.getSource())
                        .build())
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }
}
