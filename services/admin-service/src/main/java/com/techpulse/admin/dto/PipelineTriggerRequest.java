package com.techpulse.admin.dto;

import com.techpulse.admin.model.PipelineRunSpec;
import java.util.Map;

public class PipelineTriggerRequest {

    private String preset;
    private Map<String, Object> overrides;
    private PipelineRunSpec runSpec;
    private String notes;
    private boolean force;

    public String getPreset() {
        return preset;
    }

    public void setPreset(String preset) {
        this.preset = preset;
    }

    public Map<String, Object> getOverrides() {
        return overrides;
    }

    public void setOverrides(Map<String, Object> overrides) {
        this.overrides = overrides;
    }

    public PipelineRunSpec getRunSpec() {
        return runSpec;
    }

    public void setRunSpec(PipelineRunSpec runSpec) {
        this.runSpec = runSpec;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public boolean isForce() {
        return force;
    }

    public void setForce(boolean force) {
        this.force = force;
    }
}
