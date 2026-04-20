package com.techpulse.recommendation.registry;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class FeatureRegistryQueryService {
    private final JdbcTemplate jdbcTemplate;

    public FeatureRegistryQueryService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public FeatureContract loadActiveFeatureContract() {
        String activeFeatureSetVersion =
                findActiveFeatureSetVersion()
                        .orElseThrow(
                                () ->
                                        new IllegalStateException(
                                                "No active feature_set_version is configured"));

        FeatureSetRecord featureSet =
                findFeatureSet(activeFeatureSetVersion)
                        .orElseThrow(
                                () ->
                                        new IllegalStateException(
                                                "Missing feature_set row for version "
                                                        + activeFeatureSetVersion));

        return new FeatureContract(
                featureSet.version(),
                featureSet.description(),
                findFeatureDefinitions(featureSet.version()));
    }

    public Optional<String> findActiveFeatureSetVersion() {
        List<String> versions =
                jdbcTemplate.queryForList(
                        """
            SELECT feature_set_version
            FROM active_feature_set
            ORDER BY updated_at DESC
            LIMIT 1
            """,
                        String.class);
        return versions.stream().findFirst();
    }

    public Optional<FeatureSetRecord> findFeatureSet(String featureSetVersion) {
        List<FeatureSetRecord> featureSets =
                jdbcTemplate.query(
                        """
            SELECT version, description
            FROM feature_set
            WHERE version = ?
            """,
                        (rs, rowNum) ->
                                new FeatureSetRecord(
                                        rs.getString("version"), rs.getString("description")),
                        featureSetVersion);
        return featureSets.stream().findFirst();
    }

    public List<FeatureDefinitionRecord> findFeatureDefinitions(String featureSetVersion) {
        return jdbcTemplate.query(
                """
        SELECT id, feature_name, feature_order, data_type, owner, description
        FROM feature_definition
        WHERE feature_set_version = ?
        ORDER BY feature_order ASC, feature_name ASC
        """,
                (rs, rowNum) ->
                        new FeatureDefinitionRecord(
                                rs.getString("id"),
                                featureSetVersion,
                                rs.getString("feature_name"),
                                rs.getInt("feature_order"),
                                rs.getString("data_type"),
                                rs.getString("owner"),
                                rs.getString("description")),
                featureSetVersion);
    }

    public record FeatureContract(
            String featureSetVersion,
            String featureSetDescription,
            List<FeatureDefinitionRecord> definitions) {}

    public record FeatureSetRecord(String version, String description) {}

    public record FeatureDefinitionRecord(
            String id,
            String featureSetVersion,
            String featureName,
            int featureOrder,
            String dataType,
            String owner,
            String description) {}
}
