package com.techpulse.admin.service;

import com.techpulse.admin.dto.PipelineRunResponse;
import com.techpulse.admin.dto.PipelineTriggerRequest;
import com.techpulse.admin.model.PipelineRunSpec;
import com.techpulse.admin.model.SourceRun;
import com.techpulse.admin.model.SourceRunStatus;
import com.techpulse.admin.pipeline.PipelineBackend;
import com.techpulse.admin.pipeline.PresetResolver;
import com.techpulse.admin.repository.SourceRunRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PipelineService {

    private static final Logger log = LoggerFactory.getLogger(PipelineService.class);
    private static final String PIPELINE_SOURCE = "pipeline";

    private final SourceRunRepository sourceRunRepository;
    private final PipelineBackend backend;
    private final PresetResolver presetResolver;

    public PipelineService(
            SourceRunRepository sourceRunRepository,
            PipelineBackend backend,
            PresetResolver presetResolver) {
        this.sourceRunRepository = sourceRunRepository;
        this.backend = backend;
        this.presetResolver = presetResolver;
    }

    public PipelineRunResponse triggerPipeline(PipelineTriggerRequest request) {
        // Guard: reject if a pipeline run is already RUNNING
        List<SourceRun> running =
                sourceRunRepository.findBySourceAndStatus(PIPELINE_SOURCE, SourceRunStatus.RUNNING);
        for (SourceRun r : running) {
            syncStatus(r);
        }
        running =
                sourceRunRepository.findBySourceAndStatus(PIPELINE_SOURCE, SourceRunStatus.RUNNING);
        if (!running.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Pipeline run already in progress: " + running.get(0).getSourceRunId());
        }

        // Resolve the spec
        PipelineRunSpec spec;
        String presetName = null;
        if (request.getRunSpec() != null) {
            spec = request.getRunSpec();
        } else if (request.getPreset() != null) {
            presetName = request.getPreset();
            spec = presetResolver.resolve(presetName);
            presetResolver.applyOverrides(spec, request.getOverrides());
        } else {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Either 'preset' or 'runSpec' must be provided");
        }
        if (request.isForce()) {
            spec.setForce(true);
        }

        String specHash = spec.computeHash();

        SourceRun run =
                SourceRun.builder()
                        .source(PIPELINE_SOURCE)
                        .ingestionVersion("control-plane-v1")
                        .notes(request.getNotes() != null ? request.getNotes() : "")
                        .status(SourceRunStatus.REGISTERED)
                        .startedAt(OffsetDateTime.now())
                        .runSpec(spec)
                        .specHash(specHash)
                        .preset(presetName)
                        .build();

        SourceRun saved = sourceRunRepository.save(run);
        log.info(
                "Created pipeline run: id={}, preset={}, specHash={}",
                saved.getSourceRunId(),
                presetName,
                specHash);

        // Submit to backend
        String jobName = backend.submit(saved, spec);
        saved.setJobName(jobName);
        saved.setStatus(SourceRunStatus.RUNNING);
        sourceRunRepository.save(saved);

        log.info("Pipeline run submitted: id={}, job={}", saved.getSourceRunId(), jobName);
        return PipelineRunResponse.from(saved);
    }

    public Optional<PipelineRunResponse> getRunStatus(String sourceRunId) {
        return sourceRunRepository
                .findById(sourceRunId)
                .map(
                        run -> {
                            syncStatus(run);
                            return PipelineRunResponse.from(run);
                        });
    }

    public Optional<PipelineRunResponse> getLatestRun() {
        return sourceRunRepository
                .findFirstBySourceOrderByStartedAtDesc(PIPELINE_SOURCE)
                .map(
                        run -> {
                            syncStatus(run);
                            return PipelineRunResponse.from(run);
                        });
    }

    public String getLogs(String sourceRunId, int tailLines) {
        SourceRun run =
                sourceRunRepository
                        .findById(sourceRunId)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Run not found: " + sourceRunId));
        if (run.getJobName() == null) {
            return "No job associated with this run";
        }
        return backend.getLogs(run.getJobName(), tailLines);
    }

    /** Sync status from the backend if the run is non-terminal. */
    private void syncStatus(SourceRun run) {
        if (run.getJobName() == null) {
            return;
        }
        SourceRunStatus current = run.getStatus();
        if (current == SourceRunStatus.COMPLETED || current == SourceRunStatus.FAILED) {
            return;
        }
        PipelineBackend.ExecutionStatus backendStatus = backend.getStatus(run.getJobName());
        SourceRunStatus mapped = mapStatus(backendStatus);
        if (mapped != current) {
            run.setStatus(mapped);
            if (mapped == SourceRunStatus.COMPLETED || mapped == SourceRunStatus.FAILED) {
                run.setCompletedAt(OffsetDateTime.now());
            }
            sourceRunRepository.save(run);
            log.info(
                    "Pipeline run {} status synced: {} -> {}",
                    run.getSourceRunId(),
                    current,
                    mapped);
        }
    }

    private SourceRunStatus mapStatus(PipelineBackend.ExecutionStatus status) {
        return switch (status) {
            case PENDING -> SourceRunStatus.REGISTERED;
            case RUNNING -> SourceRunStatus.RUNNING;
            case SUCCEEDED -> SourceRunStatus.COMPLETED;
            case FAILED -> SourceRunStatus.FAILED;
            case UNKNOWN -> SourceRunStatus.FAILED; // job no longer exists (deleted or TTL expired)
        };
    }
}
