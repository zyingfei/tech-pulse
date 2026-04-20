package com.techpulse.admin.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class PipelineRunSpec {

    private String runType; // "batch-etl"
    private List<String> stages; // ["ingest","resolve","load","features","index"]
    private Map<String, SourceConfig> sources;
    private FeatureConfig features;
    private IndexConfig index;
    private boolean force;
    private int maxParquetAgeHours;

    public PipelineRunSpec() {}

    // --- Getters/Setters ---

    public String getRunType() {
        return runType;
    }

    public void setRunType(String runType) {
        this.runType = runType;
    }

    public List<String> getStages() {
        return stages;
    }

    public void setStages(List<String> stages) {
        this.stages = stages;
    }

    public Map<String, SourceConfig> getSources() {
        return sources;
    }

    public void setSources(Map<String, SourceConfig> sources) {
        this.sources = sources;
    }

    public FeatureConfig getFeatures() {
        return features;
    }

    public void setFeatures(FeatureConfig features) {
        this.features = features;
    }

    public IndexConfig getIndex() {
        return index;
    }

    public void setIndex(IndexConfig index) {
        this.index = index;
    }

    public boolean isForce() {
        return force;
    }

    public void setForce(boolean force) {
        this.force = force;
    }

    public int getMaxParquetAgeHours() {
        return maxParquetAgeHours;
    }

    public void setMaxParquetAgeHours(int maxParquetAgeHours) {
        this.maxParquetAgeHours = maxParquetAgeHours;
    }

    /** Compute a deterministic SHA-256 hash of this spec's canonical JSON (sorted keys). */
    public String computeHash() {
        try {
            ObjectMapper canonical =
                    new ObjectMapper()
                            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
            byte[] json = canonical.writeValueAsBytes(this);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(json));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Failed to compute spec hash", e);
        }
    }

    /** Serialize to canonical JSON string (for passing as env var). */
    public String toJson() {
        try {
            return new ObjectMapper().writeValueAsString(this);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize spec", e);
        }
    }

    // --- Inner classes ---

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SourceConfig {
        private boolean enabled = true;
        private Integer maxRows;
        private Integer maxEvents;

        public SourceConfig() {}

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Integer getMaxRows() {
            return maxRows;
        }

        public void setMaxRows(Integer maxRows) {
            this.maxRows = maxRows;
        }

        public Integer getMaxEvents() {
            return maxEvents;
        }

        public void setMaxEvents(Integer maxEvents) {
            this.maxEvents = maxEvents;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class FeatureConfig {
        private String featureSetVersion;

        public FeatureConfig() {}

        public String getFeatureSetVersion() {
            return featureSetVersion;
        }

        public void setFeatureSetVersion(String featureSetVersion) {
            this.featureSetVersion = featureSetVersion;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class IndexConfig {
        private String indexType;
        private boolean rebuild;

        public IndexConfig() {}

        public String getIndexType() {
            return indexType;
        }

        public void setIndexType(String indexType) {
            this.indexType = indexType;
        }

        public boolean isRebuild() {
            return rebuild;
        }

        public void setRebuild(boolean rebuild) {
            this.rebuild = rebuild;
        }
    }
}
