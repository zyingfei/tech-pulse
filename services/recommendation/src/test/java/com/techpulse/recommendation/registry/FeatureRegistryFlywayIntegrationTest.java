package com.techpulse.recommendation.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.techpulse.recommendation.registry.FeatureRegistryQueryService.FeatureDefinitionRecord;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

class FeatureRegistryFlywayIntegrationTest {

    @Test
    void loadsFeatureRegistryFromTheRealFlywaySchema() throws Exception {
        assumeTrue(
                DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for this integration test");

        try (PostgreSQLContainer<?> postgres =
                new PostgreSQLContainer<>("pgvector/pgvector:pg16")
                        .withDatabaseName("techpulse")
                        .withUsername("techpulse")
                        .withPassword("techpulse")) {
            postgres.start();

            Flyway.configure()
                    .dataSource(
                            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("filesystem:" + resolveFlywayMigrationDir())
                    .load()
                    .migrate();

            DataSource dataSource =
                    new DriverManagerDataSource(
                            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            FeatureRegistryQueryService service =
                    new FeatureRegistryQueryService(new JdbcTemplate(dataSource));
            FeatureRegistryQueryService.FeatureContract contract =
                    service.loadActiveFeatureContract();

            // V8 advances active_feature_set from v1 → v2.
            assertThat(contract.featureSetVersion()).isEqualTo("v2");
            assertThat(contract.featureSetDescription())
                    .isEqualTo("Multi-window trend features + graph features + confidence");
            assertThat(contract.definitions())
                    .extracting(FeatureDefinitionRecord::featureName)
                    .containsExactly(
                            "growth_7d",
                            "growth_30d",
                            "growth_90d",
                            "momentum_7d",
                            "momentum_30d",
                            "momentum_90d",
                            "breakout_7d",
                            "breakout_30d",
                            "breakout_90d",
                            "confidence_7d",
                            "confidence_30d",
                            "confidence_90d",
                            "pagerank",
                            "bridge_score",
                            "community_size",
                            "freshness_score",
                            "semantic_similarity");
            assertThat(contract.definitions())
                    .extracting(FeatureDefinitionRecord::featureOrder)
                    .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17);
        }
    }

    private static String resolveFlywayMigrationDir() throws Exception {
        Path cwd = Path.of(System.getProperty("user.dir"));
        Path candidateFromModule =
                cwd.resolveSibling("entity-catalog").resolve("src/main/resources/db/migration");
        if (Files.exists(candidateFromModule)) {
            return candidateFromModule.toAbsolutePath().normalize().toString();
        }

        Path candidateFromRoot =
                cwd.resolve("services/entity-catalog/src/main/resources/db/migration");
        if (Files.exists(candidateFromRoot)) {
            return candidateFromRoot.toAbsolutePath().normalize().toString();
        }

        throw new IllegalStateException(
                "Unable to locate entity-catalog Flyway migrations from " + cwd);
    }
}
