package com.techpulse.admin.pipeline;

import com.techpulse.admin.model.PipelineRunSpec;
import com.techpulse.admin.model.SourceRun;

public interface PipelineBackend {

    /** Submit a pipeline run. Returns the K8s Job name (or equivalent handle). */
    String submit(SourceRun run, PipelineRunSpec spec);

    /** Query execution status from the backend. */
    ExecutionStatus getStatus(String jobName);

    /** Get log tail from the backend. */
    String getLogs(String jobName, int tailLines);

    enum ExecutionStatus {
        PENDING,
        RUNNING,
        SUCCEEDED,
        FAILED,
        UNKNOWN
    }
}
