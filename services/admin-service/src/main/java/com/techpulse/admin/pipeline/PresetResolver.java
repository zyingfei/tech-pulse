package com.techpulse.admin.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.techpulse.admin.model.PipelineRunSpec;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class PresetResolver {

    private static final Set<String> KNOWN_PRESETS =
            Set.of("smoke", "homelab_small", "homelab_full");
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());

    private final Map<String, PipelineRunSpec> cache = new ConcurrentHashMap<>();

    /** Load a preset by name and return a deep copy of the resolved spec. */
    public PipelineRunSpec resolve(String presetName) {
        if (!KNOWN_PRESETS.contains(presetName)) {
            throw new IllegalArgumentException(
                    "Unknown preset '" + presetName + "'. Valid: " + KNOWN_PRESETS);
        }
        PipelineRunSpec cached = cache.computeIfAbsent(presetName, this::loadPreset);
        return deepCopy(cached);
    }

    /** Apply dot-path overrides to a resolved spec. */
    public void applyOverrides(PipelineRunSpec spec, Map<String, Object> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return;
        }
        ObjectMapper mapper = new ObjectMapper();
        @SuppressWarnings("unchecked")
        Map<String, Object> specMap = mapper.convertValue(spec, Map.class);
        for (Map.Entry<String, Object> entry : overrides.entrySet()) {
            applyDotPath(specMap, entry.getKey(), entry.getValue());
        }
        PipelineRunSpec updated = mapper.convertValue(specMap, PipelineRunSpec.class);
        // Copy fields back to the spec object
        spec.setRunType(updated.getRunType());
        spec.setStages(updated.getStages());
        spec.setSources(updated.getSources());
        spec.setFeatures(updated.getFeatures());
        spec.setIndex(updated.getIndex());
        spec.setForce(updated.isForce());
        spec.setMaxParquetAgeHours(updated.getMaxParquetAgeHours());
    }

    public Set<String> knownPresets() {
        return KNOWN_PRESETS;
    }

    private PipelineRunSpec loadPreset(String name) {
        String path = "presets/" + name + ".yaml";
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(path)) {
            if (is == null) {
                throw new IllegalStateException("Preset file not found on classpath: " + path);
            }
            return YAML_MAPPER.readValue(is, PipelineRunSpec.class);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load preset: " + name, e);
        }
    }

    private PipelineRunSpec deepCopy(PipelineRunSpec spec) {
        ObjectMapper mapper = new ObjectMapper();
        try {
            return mapper.readValue(mapper.writeValueAsBytes(spec), PipelineRunSpec.class);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to copy spec", e);
        }
    }

    @SuppressWarnings("unchecked")
    private void applyDotPath(Map<String, Object> map, String dotPath, Object value) {
        String[] parts = dotPath.split("\\.");
        Map<String, Object> current = map;
        for (int i = 0; i < parts.length - 1; i++) {
            Object child = current.get(parts[i]);
            if (child instanceof Map) {
                current = (Map<String, Object>) child;
            } else {
                throw new IllegalArgumentException(
                        "Invalid override path: " + dotPath + " (no map at '" + parts[i] + "')");
            }
        }
        current.put(parts[parts.length - 1], value);
    }
}
