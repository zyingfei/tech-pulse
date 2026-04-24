package com.techpulse.admin.pipeline;

import com.techpulse.admin.model.PipelineRunSpec;
import com.techpulse.admin.model.SourceRun;
import io.fabric8.kubernetes.api.model.*;
import io.fabric8.kubernetes.api.model.batch.v1.Job;
import io.fabric8.kubernetes.api.model.batch.v1.JobBuilder;
import io.fabric8.kubernetes.api.model.batch.v1.JobCondition;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "techpulse.pipeline.k8s.enabled", matchIfMissing = true)
public class KubernetesJobBackend implements PipelineBackend {

    private static final Logger log = LoggerFactory.getLogger(KubernetesJobBackend.class);
    private static final String NAMESPACE = "techpulse";
    private static final String PIPELINE_IMAGE = "techpulse/pipeline:test-env";
    // Shared durable cache on the K3s host — survives pod lifecycle and is readable
    // from runner-host contexts.  The pipeline checks TECHPULSE_CACHE_ROOT first for
    // HTTP / parquet caches; HF_HOME uses the same tree for dataset + hub caches.
    private static final String CACHE_HOST_PATH = "/var/cache/techpulse";
    private static final String CACHE_MOUNT_PATH = "/app/cache";
    // tp-worker GID on the alpha host — lets the pod (running as root) write
    // files group-owned by tp-worker so runner-side reads work.
    private static final long TP_WORKER_GID = 1000L;

    private final KubernetesClient kubernetesClient;

    @Value("${techpulse.pipeline.image:" + PIPELINE_IMAGE + "}")
    private String pipelineImage;

    public KubernetesJobBackend(KubernetesClient kubernetesClient) {
        this.kubernetesClient = kubernetesClient;
    }

    @Override
    public String submit(SourceRun run, PipelineRunSpec spec) {
        String jobName = "pipeline-" + run.getSourceRunId().substring(0, 8);

        // Delete any existing job with the same name
        kubernetesClient.batch().v1().jobs().inNamespace(NAMESPACE).withName(jobName).delete();

        Job job = buildJob(jobName, run, spec);

        kubernetesClient.batch().v1().jobs().inNamespace(NAMESPACE).resource(job).create();
        log.info("Created pipeline Job: {}", jobName);
        return jobName;
    }

    /** Visible for testing — builds the Job spec without touching Kubernetes. */
    Job buildJob(String jobName, SourceRun run, PipelineRunSpec spec) {
        List<EnvVar> envVars = buildEnvVars(run, spec);

        return new JobBuilder()
                        .withNewMetadata()
                        .withName(jobName)
                        .withNamespace(NAMESPACE)
                        .withLabels(
                                Map.of(
                                        "app.kubernetes.io/component", "pipeline",
                                        "app.kubernetes.io/managed-by", "admin-service",
                                        "techpulse.dev/source-run-id", run.getSourceRunId()))
                        .endMetadata()
                        .withNewSpec()
                        .withBackoffLimit(1)
                        .withTtlSecondsAfterFinished(3600)
                        .withNewTemplate()
                        .withNewMetadata()
                        .withLabels(Map.of("app.kubernetes.io/component", "pipeline"))
                        .endMetadata()
                        .withNewSpec()
                        .withRestartPolicy("Never")
                        .withNewSecurityContext()
                        .withFsGroup(TP_WORKER_GID)
                        .endSecurityContext()
                        .addNewContainer()
                        .withName("pipeline")
                        .withImage(pipelineImage)
                        .withImagePullPolicy("IfNotPresent")
                        .withEnv(envVars)
                        .addNewVolumeMount()
                        .withName("data")
                        .withMountPath("/app/data")
                        .endVolumeMount()
                        .addNewVolumeMount()
                        .withName("cache")
                        .withMountPath(CACHE_MOUNT_PATH)
                        .endVolumeMount()
                        .withNewResources()
                        .addToRequests("memory", new Quantity("4Gi"))
                        .addToRequests("cpu", new Quantity("500m"))
                        // homelab_full streams up to 42 M HN + 40 M GitHub rows;
                        // peak polars memory stays under 24 Gi with streaming joins
                        // but the 8 Gi default tripped OOM in testing.  Alpha has
                        // 96 Gi RAM so 32 Gi gives comfortable headroom.
                        .addToLimits("memory", new Quantity("32Gi"))
                        .endResources()
                        .endContainer()
                        .addNewVolume()
                        .withName("data")
                        .withNewPersistentVolumeClaim()
                        .withClaimName("pipeline-data")
                        .endPersistentVolumeClaim()
                        .endVolume()
                        .addNewVolume()
                        .withName("cache")
                        .withNewHostPath()
                        .withPath(CACHE_HOST_PATH)
                        .withType("DirectoryOrCreate")
                        .endHostPath()
                        .endVolume()
                        .endSpec()
                        .endTemplate()
                        .endSpec()
                        .build();
    }

    @Override
    public ExecutionStatus getStatus(String jobName) {
        Job job =
                kubernetesClient.batch().v1().jobs().inNamespace(NAMESPACE).withName(jobName).get();

        if (job == null) {
            return ExecutionStatus.UNKNOWN;
        }
        if (job.getStatus() == null || job.getStatus().getConditions() == null) {
            Integer active = job.getStatus() != null ? job.getStatus().getActive() : null;
            return (active != null && active > 0)
                    ? ExecutionStatus.RUNNING
                    : ExecutionStatus.PENDING;
        }
        for (JobCondition condition : job.getStatus().getConditions()) {
            if ("Complete".equals(condition.getType()) && "True".equals(condition.getStatus())) {
                return ExecutionStatus.SUCCEEDED;
            }
            if ("Failed".equals(condition.getType()) && "True".equals(condition.getStatus())) {
                return ExecutionStatus.FAILED;
            }
        }
        return ExecutionStatus.RUNNING;
    }

    @Override
    public String getLogs(String jobName, int tailLines) {
        try {
            return kubernetesClient
                    .pods()
                    .inNamespace(NAMESPACE)
                    .withLabel("job-name", jobName)
                    .list()
                    .getItems()
                    .stream()
                    .findFirst()
                    .map(
                            pod ->
                                    kubernetesClient
                                            .pods()
                                            .inNamespace(NAMESPACE)
                                            .withName(pod.getMetadata().getName())
                                            .tailingLines(tailLines)
                                            .getLog())
                    .orElse("No pod found for job: " + jobName);
        } catch (Exception e) {
            log.warn("Failed to get logs for job {}: {}", jobName, e.getMessage());
            return "Error retrieving logs: " + e.getMessage();
        }
    }

    private List<EnvVar> buildEnvVars(SourceRun run, PipelineRunSpec spec) {
        List<EnvVar> envVars = new ArrayList<>();

        // Primary: pass the full resolved spec as JSON
        envVars.add(
                new EnvVarBuilder()
                        .withName("PIPELINE_RUN_SPEC_JSON")
                        .withValue(spec.toJson())
                        .build());

        // Pass source run ID for lineage
        envVars.add(
                new EnvVarBuilder()
                        .withName("SOURCE_RUN_ID")
                        .withValue(run.getSourceRunId())
                        .build());

        // Infrastructure env vars (always required)
        envVars.add(
                new EnvVarBuilder()
                        .withName("DATABASE_URL")
                        .withValue("postgresql://techpulse:techpulse@postgres:5432/techpulse")
                        .build());
        envVars.add(
                new EnvVarBuilder()
                        .withName("MEILI_URL")
                        .withValue("http://meilisearch:7700")
                        .build());
        // Must match MEILI_MASTER_KEY in deploy/k3s/meilisearch.yaml (the
        // value Meili initialized its data dir with) and the gateway env.
        // Omitting the key makes Build Search Index fail with
        // `invalid_api_key` as soon as it tries to write the technology
        // index. A follow-up will source all three from a shared Secret;
        // until then, this literal is the cross-service contract.
        envVars.add(
                new EnvVarBuilder()
                        .withName("MEILI_MASTER_KEY")
                        .withValue("techpulse-alpha-master-key")
                        .build());

        // Point all caches at the shared host-path mount so downloads (Wikidata
        // SPARQL, HF datasets, GH Archive, deps.dev) happen strictly once per
        // source across pod invocations and runner jobs.
        envVars.add(
                new EnvVarBuilder()
                        .withName("TECHPULSE_CACHE_ROOT")
                        .withValue(CACHE_MOUNT_PATH)
                        .build());
        envVars.add(
                new EnvVarBuilder()
                        .withName("HF_HOME")
                        .withValue(CACHE_MOUNT_PATH + "/huggingface")
                        .build());

        // Forward the preset name so the pipeline's parquet cache can scope
        // outputs per profile (smoke / homelab_small / homelab_full).  Without
        // this, a homelab_full run would hit stale homelab_small cached outputs.
        if (run.getPreset() != null && !run.getPreset().isBlank()) {
            envVars.add(
                    new EnvVarBuilder()
                            .withName("TECHPULSE_CORPUS_PROFILE")
                            .withValue(run.getPreset())
                            .build());
        }

        // HF token from secret (optional)
        envVars.add(
                new EnvVarBuilder()
                        .withName("HF_TOKEN")
                        .withNewValueFrom()
                        .withNewSecretKeyRef()
                        .withName("pipeline-secrets")
                        .withKey("hf-token")
                        .withOptional(true)
                        .endSecretKeyRef()
                        .endValueFrom()
                        .build());

        // Force re-ingest when requested
        if (spec.isForce()) {
            envVars.add(new EnvVarBuilder().withName("PIPELINE_FORCE").withValue("1").build());
        }

        // Gate Stage 6 (ML training) on the "train" stage being listed in the
        // run spec. The Python pipeline checks PIPELINE_TRAIN=1 before adding
        // the Build Training Labels + Train Engagement Ranker + Compute
        // Embeddings steps to the plan, so we translate the stage request into
        // the env var here — keeping the admin-service API uniform (just the
        // stages list) and avoiding a bespoke boolean field.
        if (spec.getStages() != null && spec.getStages().contains("train")) {
            envVars.add(new EnvVarBuilder().withName("PIPELINE_TRAIN").withValue("1").build());
        }

        return envVars;
    }
}
