package com.techpulse.entity.catalog.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.techpulse.proto.catalog.Entity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

class JdbcCatalogRepositoryIntegrationTest {

    @Test
    void readsEntitiesAndAliasesFromTheRealFlywaySchema() throws Exception {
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
            JdbcCatalogRepository repository =
                    new JdbcCatalogRepository(new NamedParameterJdbcTemplate(dataSource));

            CatalogSearchResult searchResult = repository.searchEntities("kubernetes", 10, 0);
            assertThat(searchResult.totalCount()).isEqualTo(1);
            assertThat(searchResult.entities()).hasSize(1);

            Entity kubernetes = searchResult.entities().get(0);
            assertThat(kubernetes.getId()).isEqualTo("kubernetes");
            assertThat(kubernetes.getCanonicalName()).isEqualTo("Kubernetes");
            assertThat(kubernetes.getAliasesList()).containsExactly("k8s");
            assertThat(kubernetes.getMaturityRef().getKey()).isEqualTo("mature");

            assertThat(repository.resolveAlias("k8s")).contains("kubernetes");
            assertThat(repository.getEntity("java")).isPresent();

            List<Entity> entities = repository.batchGetEntities(List.of("kubernetes", "java"));
            assertThat(entities).extracting(Entity::getId).containsExactly("kubernetes", "java");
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
