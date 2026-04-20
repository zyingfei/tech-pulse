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

        List<EnvVar> envVars = buildEnvVars(run, spec);

        Job job =
                new JobBuilder()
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
                        .addNewContainer()
                        .withName("pipeline")
                        .withImage(pipelineImage)
                        .withImagePullPolicy("IfNotPresent")
                        .withEnv(envVars)
                        .addNewVolumeMount()
                        .withName("data")
                        .withMountPath("/app/data")
                        .endVolumeMount()
                        .withNewResources()
                        .addToRequests("memory", new Quantity("4Gi"))
                        .addToRequests("cpu", new Quantity("500m"))
                        .addToLimits("memory", new Quantity("12Gi"))
                        .endResources()
                        .endContainer()
                        .addNewVolume()
                        .withName("data")
                        .withNewPersistentVolumeClaim()
                        .withClaimName("pipeline-data")
                        .endPersistentVolumeClaim()
                        .endVolume()
                        .endSpec()
                        .endTemplate()
                        .endSpec()
                        .build();

        kubernetesClient.batch().v1().jobs().inNamespace(NAMESPACE).resource(job).create();
        log.info("Created pipeline Job: {}", jobName);
        return jobName;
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
            envVars.add(
                    new EnvVarBuilder()
                            .withName("PIPELINE_FORCE")
                            .withValue("1")
                            .build());
        }

        return envVars;
    }
}
