package com.techpulse.recommendation.registry;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.recommendation.registry.FeatureRegistryQueryService.FeatureDefinitionRecord;
import java.sql.Connection;
import java.sql.Statement;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class FeatureRegistryQueryServiceTest {

    @Test
    void loadsActiveFeatureSetV1InFeatureOrder() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:feature_registry;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");

        initializeSchema(dataSource);
        seedData(dataSource);

        FeatureRegistryQueryService service =
                new FeatureRegistryQueryService(new JdbcTemplate(dataSource));
        FeatureRegistryQueryService.FeatureContract contract = service.loadActiveFeatureContract();

        assertThat(contract.featureSetVersion()).isEqualTo("v1");
        assertThat(contract.featureSetDescription()).isEqualTo("Initial ranking feature contract");
        assertThat(contract.definitions())
                .extracting(FeatureDefinitionRecord::featureName)
                .containsExactly("pagerank", "bridge_score", "community_size");
        assertThat(contract.definitions())
                .extracting(FeatureDefinitionRecord::featureOrder)
                .containsExactly(1, 2, 3);
    }

    private static void initializeSchema(DataSource dataSource) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(
                    """
          CREATE TABLE feature_set (
              version TEXT PRIMARY KEY,
              description TEXT,
              created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
          )
          """);
            statement.execute(
                    """
          CREATE TABLE feature_definition (
              id TEXT PRIMARY KEY,
              feature_set_version TEXT NOT NULL,
              feature_name TEXT NOT NULL,
              feature_order INTEGER NOT NULL,
              data_type TEXT NOT NULL,
              owner TEXT NOT NULL,
              description TEXT,
              created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
          )
          """);
            statement.execute(
                    """
          CREATE TABLE active_feature_set (
              id TEXT PRIMARY KEY,
              feature_set_version TEXT NOT NULL,
              updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
          )
          """);
        }
    }

    private static void seedData(DataSource dataSource) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update(
                "INSERT INTO feature_set (version, description) VALUES (?, ?)",
                "v1",
                "Initial ranking feature contract");
        jdbcTemplate.update(
                "INSERT INTO feature_set (version, description) VALUES (?, ?)",
                "v2",
                "Future ranking contract");
        jdbcTemplate.update(
                "INSERT INTO feature_definition (id, feature_set_version, feature_name, feature_order, data_type, owner, description) VALUES (?, ?, ?, ?, ?, ?, ?)",
                "feat-v1-2",
                "v1",
                "bridge_score",
                2,
                "float",
                "offline_feature",
                "Graph bridge centrality");
        jdbcTemplate.update(
                "INSERT INTO feature_definition (id, feature_set_version, feature_name, feature_order, data_type, owner, description) VALUES (?, ?, ?, ?, ?, ?, ?)",
                "feat-v1-1",
                "v1",
                "pagerank",
                1,
                "float",
                "offline_feature",
                "PageRank centrality score");
        jdbcTemplate.update(
                "INSERT INTO feature_definition (id, feature_set_version, feature_name, feature_order, data_type, owner, description) VALUES (?, ?, ?, ?, ?, ?, ?)",
                "feat-v1-3",
                "v1",
                "community_size",
                3,
                "int",
                "offline_feature",
                "Louvain community size");
        jdbcTemplate.update(
                "INSERT INTO active_feature_set (id, feature_set_version) VALUES (?, ?)",
                "default",
                "v1");
    }
}
