package com.techpulse.admin.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.admin.model.PipelineRunSpec;
import com.techpulse.admin.model.SourceRun;
import com.techpulse.admin.model.SourceRunStatus;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.batch.v1.Job;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Locks the Kubernetes Job spec produced by {@link KubernetesJobBackend#buildJob}.
 *
 * <p>The shared-cache wiring is easy to regress silently (a volume mount
 * dropped, an env var renamed).  These tests pin the exact contract so any
 * deviation fails in CI instead of at the next pipeline run.
 */
class KubernetesJobBackendTest {

    private final KubernetesJobBackend backend = new KubernetesJobBackend(null);

    private SourceRun buildRun() {
        SourceRun run =
                SourceRun.builder()
                        .source("pipeline")
                        .ingestionVersion("control-plane-v1")
                        .notes("")
                        .status(SourceRunStatus.REGISTERED)
                        .startedAt(OffsetDateTime.now())
                        .build();
        try {
            java.lang.reflect.Field f = SourceRun.class.getDeclaredField("sourceRunId");
            f.setAccessible(true);
            f.set(run, "abcdef12-3456-7890-abcd-ef1234567890");
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("unable to set sourceRunId for test", e);
        }
        return run;
    }

    private Job buildJob() {
        PipelineRunSpec spec = new PipelineRunSpec();
        spec.setRunType("batch-etl");
        SourceRun run = buildRun();
        String name = "pipeline-" + run.getSourceRunId().substring(0, 8);
        return backend.buildJob(name, run, spec);
    }

    @Test
    void jobSpecIncludesSharedCacheHostPathVolume() {
        Job job = buildJob();

        List<Volume> volumes = job.getSpec().getTemplate().getSpec().getVolumes();
        Volume cacheVolume =
                volumes.stream()
                        .filter(v -> "cache".equals(v.getName()))
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new AssertionError(
                                                "cache volume missing from Job spec: "
                                                        + volumes));
        assertThat(cacheVolume.getHostPath()).isNotNull();
        assertThat(cacheVolume.getHostPath().getPath()).isEqualTo("/var/cache/techpulse");
        assertThat(cacheVolume.getHostPath().getType()).isEqualTo("DirectoryOrCreate");
    }

    @Test
    void containerMountsCacheAtAppCache() {
        Job job = buildJob();

        List<VolumeMount> mounts =
                job.getSpec().getTemplate().getSpec().getContainers().get(0).getVolumeMounts();
        VolumeMount cacheMount =
                mounts.stream().filter(m -> "cache".equals(m.getName())).findFirst().orElseThrow();
        assertThat(cacheMount.getMountPath()).isEqualTo("/app/cache");
    }

    @Test
    void envVarsPointAllCachesAtSharedMount() {
        Job job = buildJob();

        Map<String, String> env =
                toMap(job.getSpec().getTemplate().getSpec().getContainers().get(0).getEnv());
        assertThat(env)
                .containsEntry("TECHPULSE_CACHE_ROOT", "/app/cache")
                .containsEntry("HF_HOME", "/app/cache/huggingface");
    }

    @Test
    void meilisearchMasterKeyComesFromSecret() {
        Job job = buildJob();

        EnvVar meiliKey =
                job.getSpec().getTemplate().getSpec().getContainers().get(0).getEnv().stream()
                        .filter(env -> "MEILI_MASTER_KEY".equals(env.getName()))
                        .findFirst()
                        .orElseThrow();

        assertThat(meiliKey.getValue()).isNull();
        assertThat(meiliKey.getValueFrom()).isNotNull();
        assertThat(meiliKey.getValueFrom().getSecretKeyRef().getName())
                .isEqualTo("meilisearch-secrets");
        assertThat(meiliKey.getValueFrom().getSecretKeyRef().getKey()).isEqualTo("master-key");
    }

    @Test
    void podSecurityContextSetsFsGroupForSharedCacheAccess() {
        Job job = buildJob();

        assertThat(job.getSpec().getTemplate().getSpec().getSecurityContext()).isNotNull();
        assertThat(job.getSpec().getTemplate().getSpec().getSecurityContext().getFsGroup())
                .isEqualTo(1000L);
    }

    @Test
    void originalPipelineDataPvcMountIsUnchanged() {
        // Regression guard: the cache wiring must not disturb the existing
        // /app/data PVC which holds pipeline outputs.
        Job job = buildJob();

        Volume dataVolume =
                job.getSpec().getTemplate().getSpec().getVolumes().stream()
                        .filter(v -> "data".equals(v.getName()))
                        .findFirst()
                        .orElseThrow();
        assertThat(dataVolume.getPersistentVolumeClaim()).isNotNull();
        assertThat(dataVolume.getPersistentVolumeClaim().getClaimName()).isEqualTo("pipeline-data");

        VolumeMount dataMount =
                job.getSpec().getTemplate().getSpec().getContainers().get(0).getVolumeMounts()
                        .stream()
                        .filter(m -> "data".equals(m.getName()))
                        .findFirst()
                        .orElseThrow();
        assertThat(dataMount.getMountPath()).isEqualTo("/app/data");
    }

    private static Map<String, String> toMap(List<EnvVar> envs) {
        return envs.stream()
                .filter(e -> e.getValue() != null)
                .collect(
                        java.util.stream.Collectors.toMap(
                                EnvVar::getName, EnvVar::getValue, (a, b) -> a));
    }
}
