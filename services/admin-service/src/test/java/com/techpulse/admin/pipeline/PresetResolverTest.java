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
        // dq-v1 added the 'enrich' stage between 'load' and 'features' for
        // semantic-edge extraction + phantom cleanup.
        assertThat(spec.getStages())
                .containsExactly("ingest", "resolve", "load", "enrich", "features", "index");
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

    /**
     * Regression guard: the admin-service preset YAML and the Python
     * CORPUS_PROFILES dict in pipeline/src/prefect_pipeline.py must carry
     * identical source-limit values.  Drift caused a silent 1M-vs-2M GitHub
     * row cap on homelab_full before PR #55+.  If you change either file,
     * change the other too.
     */
    @Test
    void homelabFullPresetSourceLimits() {
        PipelineRunSpec spec = resolver.resolve("homelab_full");
        var sources = spec.getSources();

        assertThat(sources.get("wikidata").getMaxRows()).isEqualTo(50000);
        assertThat(sources.get("gh_archive").getMaxEvents()).isEqualTo(5_000_000);
        assertThat(sources.get("github_hf").getMaxRows()).isEqualTo(10_000_000);
        assertThat(sources.get("hn_hf").getMaxRows()).isEqualTo(42_000_000);
    }

    @Test
    void homelabSmallPresetSourceLimits() {
        PipelineRunSpec spec = resolver.resolve("homelab_small");
        var sources = spec.getSources();

        assertThat(sources.get("wikidata").getMaxRows()).isEqualTo(5000);
        assertThat(sources.get("gh_archive").getMaxEvents()).isEqualTo(20000);
        assertThat(sources.get("github_hf").getMaxRows()).isEqualTo(100000);
        assertThat(sources.get("hn_hf").getMaxRows()).isEqualTo(50000);
    }
}
