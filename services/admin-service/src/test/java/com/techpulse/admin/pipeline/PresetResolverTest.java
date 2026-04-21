package com.techpulse.admin.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.techpulse.admin.model.PipelineRunSpec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PresetResolverTest {

    private final PresetResolver resolver = new PresetResolver();

    @Test
    void resolvesHomelabSmallPresetWithDefaultStages() {
        PipelineRunSpec spec = resolver.resolve("homelab_small");
        assertThat(spec.getRunType()).isEqualTo("batch-etl");
        assertThat(spec.getStages())
                .containsExactly("ingest", "resolve", "load", "features", "index");
    }

    @Test
    void unknownPresetThrows() {
        assertThatThrownBy(() -> resolver.resolve("does-not-exist"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown preset");
    }

    @Test
    void overrideReplacesStagesList() {
        PipelineRunSpec spec = resolver.resolve("homelab_small");
        resolver.applyOverrides(
                spec, Map.of("stages", List.of("load", "features", "index")));
        assertThat(spec.getStages()).containsExactly("load", "features", "index");
        // Other fields untouched
        assertThat(spec.getRunType()).isEqualTo("batch-etl");
        assertThat(spec.getSources()).isNotEmpty();
    }

    @Test
    void overrideSurvivesJsonSerialisationRoundTrip() {
        // The Kubernetes backend sends spec.toJson() to the pipeline pod — ensure
        // stage overrides make it through the serialisation.
        PipelineRunSpec spec = resolver.resolve("homelab_small");
        resolver.applyOverrides(spec, Map.of("stages", List.of("load", "features")));
        String json = spec.toJson();
        assertThat(json).contains("\"stages\":[\"load\",\"features\"]");
    }

    @Test
    void forceOverridePersists() {
        PipelineRunSpec spec = resolver.resolve("homelab_small");
        assertThat(spec.isForce()).isFalse();
        resolver.applyOverrides(spec, Map.of("force", true));
        assertThat(spec.isForce()).isTrue();
    }
}
