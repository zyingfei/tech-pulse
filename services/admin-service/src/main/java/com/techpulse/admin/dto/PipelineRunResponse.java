package com.techpulse.admin.dto;

import com.techpulse.admin.model.PipelineRunSpec;
import com.techpulse.admin.model.SourceRun;
import java.time.OffsetDateTime;

public class PipelineRunResponse {

    private String sourceRunId;
    private String status;
    private String preset;
    private String specHash;
    private PipelineRunSpec runSpec;
    private String jobName;
    private String notes;
    private OffsetDateTime startedAt;
    private OffsetDateTime completedAt;

    public static PipelineRunResponse from(SourceRun run) {
        PipelineRunResponse resp = new PipelineRunResponse();
        resp.sourceRunId = run.getSourceRunId();
        resp.status = run.getStatus().name();
        resp.preset = run.getPreset();
        resp.specHash = run.getSpecHash();
        resp.runSpec = run.getRunSpec();
        resp.jobName = run.getJobName();
        resp.notes = run.getNotes();
        resp.startedAt = run.getStartedAt();
        resp.completedAt = run.getCompletedAt();
        return resp;
    }

    // --- Getters ---

    public String getSourceRunId() {
        return sourceRunId;
    }

    public String getStatus() {
        return status;
    }

    public String getPreset() {
        return preset;
    }

    public String getSpecHash() {
        return specHash;
    }

    public PipelineRunSpec getRunSpec() {
        return runSpec;
    }

    public String getJobName() {
        return jobName;
    }

    public String getNotes() {
        return notes;
    }

    public OffsetDateTime getStartedAt() {
        return startedAt;
    }

    public OffsetDateTime getCompletedAt() {
        return completedAt;
    }
}
