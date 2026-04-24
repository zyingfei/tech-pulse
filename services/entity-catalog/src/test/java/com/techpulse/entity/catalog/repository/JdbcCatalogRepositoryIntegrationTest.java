package com.techpulse.entity.catalog.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntitySimilarity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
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
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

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

            List<AliasEnrichment> aliases = repository.listAliasEnrichment();
            assertThat(aliases)
                    .filteredOn(alias -> alias.getAliasText().equals("k8s"))
                    .singleElement()
                    .satisfies(
                            alias -> {
                                assertThat(alias.getEntityId()).isEqualTo("kubernetes");
                                assertThat(alias.getMatchPolicy()).isEqualTo("body_allowed");
                                assertThat(alias.getAliasKind()).isEqualTo("unknown");
                                assertThat(alias.getSurfaceable()).isTrue();
                                assertThat(alias.getAmbiguityScore()).isEqualTo(0.0f);
                            });
            assertThat(
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT COUNT(*)
                                      FROM information_schema.columns
                                     WHERE table_name = 'technology_alias'
                                       AND column_name = 'match_policy'
                                    """,
                                    Integer.class))
                    .isEqualTo(1);
        }
    }

    @Test
    void nearestEntitiesReturnsExpectedNearestNeighborAboveThreshold() throws Exception {
        assumeTrue(
                DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for this integration test");

        try (PostgreSQLContainer<?> postgres = startPostgres()) {
            JdbcTemplate jdbcTemplate = migrateAndCreateJdbcTemplate(postgres);
            JdbcCatalogRepository repository =
                    new JdbcCatalogRepository(
                            new NamedParameterJdbcTemplate(createDataSource(postgres)));

            seedTechnology(jdbcTemplate, "docker", "Docker");
            seedTechnology(jdbcTemplate, "java", "Java");
            seedEmbedding(jdbcTemplate, "docker", vectorLiteral(0));
            seedEmbedding(jdbcTemplate, "java", vectorLiteral(1));

            List<EntitySimilarity> matches =
                    repository.nearestEntities(unitVector(0), 5, 0.35f);

            assertThat(matches).isNotEmpty();
            assertThat(matches.get(0).getEntityId()).isEqualTo("docker");
            assertThat(matches.get(0).getSimilarity()).isGreaterThan(0.99f);
        }
    }

    @Test
    void nearestEntitiesHonorsSimilarityThreshold() throws Exception {
        assumeTrue(
                DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for this integration test");

        try (PostgreSQLContainer<?> postgres = startPostgres()) {
            JdbcTemplate jdbcTemplate = migrateAndCreateJdbcTemplate(postgres);
            JdbcCatalogRepository repository =
                    new JdbcCatalogRepository(
                            new NamedParameterJdbcTemplate(createDataSource(postgres)));

            seedTechnology(jdbcTemplate, "docker", "Docker");
            seedEmbedding(jdbcTemplate, "docker", vectorLiteral(0));

            List<EntitySimilarity> matches =
                    repository.nearestEntities(unitVector(1), 5, 0.95f);

            assertThat(matches).isEmpty();
        }
    }

    private static void seedTechnology(JdbcTemplate jdbcTemplate, String id, String name) {
        jdbcTemplate.update(
                """
                INSERT INTO technology (id, name)
                VALUES (?, ?)
                ON CONFLICT (id) DO NOTHING
                """,
                id,
                name);
    }

    private static void seedEmbedding(JdbcTemplate jdbcTemplate, String techId, String vectorLiteral) {
        jdbcTemplate.update(
                """
                INSERT INTO technology_embedding (tech_id, embedding, version, updated_at)
                VALUES (?, CAST(? AS vector), ?, now())
                ON CONFLICT (tech_id) DO UPDATE
                SET embedding = EXCLUDED.embedding,
                    version = EXCLUDED.version,
                    updated_at = EXCLUDED.updated_at
                """,
                techId,
                vectorLiteral,
                "all-MiniLM-L6-v2");
    }

    @Test
    void migratesActiveShadowSchemaAndEnforcesScopedSlotUniqueness() throws Exception {
        assumeTrue(
                DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for this integration test");

        try (PostgreSQLContainer<?> postgres = startPostgres()) {
            JdbcTemplate jdbcTemplate = migrateAndCreateJdbcTemplate(postgres);

            assertThat(
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT COUNT(*)
                                      FROM information_schema.columns
                                     WHERE table_name = 'model_registry_entry'
                                       AND column_name = 'slot'
                                    """,
                                    Integer.class))
                    .isEqualTo(1);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT slot
                                      FROM model_registry_entry
                                     WHERE model_id = 'baseline-linear-v1'
                                    """,
                                    String.class))
                    .isEqualTo("active");
            assertThat(tableExists(jdbcTemplate, "shadow_sampling_policy")).isTrue();
            assertThat(tableExists(jdbcTemplate, "shadow_eval_observation")).isTrue();
            assertThat(tableExists(jdbcTemplate, "model_slot_transition")).isTrue();
            assertThat(
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT model_id
                                      FROM model_registry_entry
                                     WHERE surface_scope = 'browser_sidepanel'
                                       AND model_family = 'browser_ranker'
                                       AND slot = 'active'
                                    """,
                                    String.class))
                    .isEqualTo("baseline-linear-browser-v1");
            assertThat(
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT enabled
                                      FROM shadow_sampling_policy
                                     WHERE surface_scope = 'browser_sidepanel'
                                       AND model_family = 'browser_ranker'
                                    """,
                                    Boolean.class))
                    .isFalse();
            assertThat(
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT sample_rate
                                      FROM shadow_sampling_policy
                                     WHERE surface_scope = 'browser_sidepanel'
                                       AND model_family = 'browser_ranker'
                                    """,
                                    Double.class))
                    .isEqualTo(0.0d);

            jdbcTemplate.update(
                    """
                    INSERT INTO model_registry_entry (
                        model_id, version, artifact_url, metrics, status, surface_scope, model_family, slot
                    ) VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)
                    """,
                    "active-browser-ranker-v1",
                    "v1",
                    "s3://models/active-browser-ranker-v1",
                    "{}",
                    "active",
                    "test_surface",
                    "test_family",
                    "active");
            jdbcTemplate.update(
                    """
                    INSERT INTO model_registry_entry (
                        model_id, version, artifact_url, metrics, status, surface_scope, model_family, slot
                    ) VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)
                    """,
                    "shadow-browser-ranker-v1",
                    "v1",
                    "s3://models/shadow-browser-ranker-v1",
                    "{}",
                    "candidate",
                    "test_surface",
                    "test_family",
                    "shadow");
            jdbcTemplate.update(
                    """
                    INSERT INTO model_registry_entry (
                        model_id, version, artifact_url, metrics, status, surface_scope, model_family, slot
                    ) VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)
                    """,
                    "legacy-active-browser-ranker-v1",
                    "v1",
                    "s3://models/legacy-active-browser-ranker-v1",
                    "{}",
                    "active",
                    null,
                    "browser_ranker",
                    "active");

            assertThatThrownBy(
                            () ->
                                    jdbcTemplate.update(
                                            """
                                            INSERT INTO model_registry_entry (
                                                model_id,
                                                version,
                                                artifact_url,
                                                metrics,
                                                status,
                                                surface_scope,
                                                model_family,
                                                slot
                                            ) VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)
                                            """,
                                            "active-browser-ranker-v2",
                                            "v2",
                                            "s3://models/active-browser-ranker-v2",
                                            "{}",
                                            "active",
                                            "test_surface",
                                            "test_family",
                                            "active"))
                    .isInstanceOf(DataAccessException.class);
        }
    }

    private static PostgreSQLContainer<?> startPostgres() {
        PostgreSQLContainer<?> postgres =
                new PostgreSQLContainer<>("pgvector/pgvector:pg16")
                        .withDatabaseName("techpulse")
                        .withUsername("techpulse")
                        .withPassword("techpulse");
        postgres.start();
        return postgres;
    }

    private static JdbcTemplate migrateAndCreateJdbcTemplate(PostgreSQLContainer<?> postgres)
            throws Exception {
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("filesystem:" + resolveFlywayMigrationDir())
                .load()
                .migrate();

        return new JdbcTemplate(createDataSource(postgres));
    }

    private static DataSource createDataSource(PostgreSQLContainer<?> postgres) {
        return new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static boolean tableExists(JdbcTemplate jdbcTemplate, String tableName) {
        Integer count =
                jdbcTemplate.queryForObject(
                        """
                        SELECT COUNT(*)
                          FROM information_schema.tables
                         WHERE table_schema = 'public'
                           AND table_name = ?
                        """,
                        Integer.class,
                        tableName);
        return count != null && count == 1;
    }

    private static float[] unitVector(int index) {
        float[] vector = new float[384];
        vector[index] = 1.0f;
        return vector;
    }

    private static String vectorLiteral(int index) {
        StringBuilder builder = new StringBuilder(768);
        builder.append('[');
        for (int i = 0; i < 384; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(i == index ? '1' : '0');
        }
        builder.append(']');
        return builder.toString();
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
