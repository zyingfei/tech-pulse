package com.techpulse.admin.pipeline;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "techpulse.pipeline.k8s.enabled", matchIfMissing = true)
public class KubernetesClientConfig {

    /**
     * Fabric8 KubernetesClient does not ship a Spring Boot auto-configure bean. This bean uses
     * in-cluster config when running inside K8s and falls back to the local kubeconfig file for
     * local development.
     */
    @Bean
    public KubernetesClient kubernetesClient() {
        return new KubernetesClientBuilder().build();
    }
}
