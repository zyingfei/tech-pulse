package com.techpulse.entity.catalog.repository;

import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityEmbedding;
import com.techpulse.proto.catalog.EntitySimilarity;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcCatalogRepository implements CatalogRepository {
    private static final Logger log = LoggerFactory.getLogger(JdbcCatalogRepository.class);

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcCatalogRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public CatalogSearchResult searchEntities(String query, int limit, int offset) {
        List<Entity> matches = loadMatchingEntities(query);
        int totalCount = matches.size();
        int effectiveLimit = limit > 0 ? limit : Integer.MAX_VALUE;
        int effectiveOffset = Math.max(0, offset);

        if (effectiveOffset >= totalCount) {
            return new CatalogSearchResult(List.of(), totalCount);
        }

        int endIndex = Math.min(totalCount, effectiveOffset + effectiveLimit);
        return new CatalogSearchResult(matches.subList(effectiveOffset, endIndex), totalCount);
    }

    @Override
    public Optional<String> resolveAlias(String alias) {
        String normalizedAlias = normalize(alias);
        if (normalizedAlias.isEmpty()) {
            return Optional.empty();
        }

        MapSqlParameterSource params = new MapSqlParameterSource("alias", normalizedAlias);

        List<String> directMatches =
                jdbcTemplate.queryForList(
                        """
            SELECT id
            FROM technology
            WHERE (lower(id) = :alias OR lower(name) = :alias)
              AND suppressed_at IS NULL
            ORDER BY CASE WHEN lower(id) = :alias THEN 0 ELSE 1 END
            """,
                        params,
                        String.class);
        if (!directMatches.isEmpty()) {
            return Optional.of(directMatches.get(0));
        }

        List<String> aliasMatches =
                jdbcTemplate.queryForList(
                        """
            SELECT t.id
            FROM technology_alias a
            JOIN technology t ON t.id = a.tech_id
            WHERE lower(a.alias) = :alias
              AND t.suppressed_at IS NULL
            ORDER BY t.id
            """,
                        params,
                        String.class);
        return aliasMatches.stream().findFirst();
    }

    @Override
    public Optional<Entity> getEntity(String id) {
        String normalizedId = normalize(id);
        if (normalizedId.isEmpty()) {
            return Optional.empty();
        }

        List<Entity> entities = loadEntitiesByIds(List.of(normalizedId));
        return entities.stream().findFirst();
    }

    @Override
    public List<Entity> batchGetEntities(List<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }

        Map<String, Entity> entitiesById = new LinkedHashMap<>();
        for (Entity entity :
                loadEntitiesByIds(ids.stream().map(JdbcCatalogRepository::normalize).toList())) {
            entitiesById.putIfAbsent(normalize(entity.getId()), entity);
        }

        List<Entity> ordered = new ArrayList<>(ids.size());
        for (String id : ids) {
            Entity entity = entitiesById.get(normalize(id));
            if (entity != null) {
                ordered.add(entity);
            }
        }
        return ordered;
    }

    @Override
    public List<EntityEmbedding> batchGetEmbeddings(List<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }

        MapSqlParameterSource params =
                new MapSqlParameterSource(
                        "ids", ids.stream().map(JdbcCatalogRepository::normalize).toList());
        Map<String, EntityEmbedding> embeddingsById = new LinkedHashMap<>();
        jdbcTemplate.query(
                """
                SELECT te.tech_id, te.embedding::text AS embedding_text, COALESCE(te.version, '') AS version
                FROM technology_embedding te
                WHERE lower(te.tech_id) IN (:ids)
                ORDER BY te.tech_id ASC
                """,
                params,
                rs -> {
                    EntityEmbedding embedding =
                            EntityEmbedding.newBuilder()
                                    .setId(rs.getString("tech_id"))
                                    .addAllEmbedding(parseVector(rs.getString("embedding_text")))
                                    .setModelVersion(Objects.toString(rs.getString("version"), ""))
                                    .build();
                    embeddingsById.putIfAbsent(normalize(embedding.getId()), embedding);
                });

        List<EntityEmbedding> ordered = new ArrayList<>(ids.size());
        for (String id : ids) {
            EntityEmbedding embedding = embeddingsById.get(normalize(id));
            if (embedding != null && embedding.getEmbeddingCount() > 0) {
                ordered.add(embedding);
            }
        }
        return ordered;
    }

    @Override
    public List<AliasEnrichment> listAliasEnrichment() {
        return jdbcTemplate.query(
                """
                SELECT
                  a.tech_id,
                  a.alias,
                  a.match_policy,
                  a.alias_kind,
                  a.surfaceable,
                  a.ambiguity_score
                FROM technology_alias a
                JOIN technology t ON t.id = a.tech_id
                WHERE t.suppressed_at IS NULL
                ORDER BY a.tech_id ASC, a.alias ASC
                """,
                new MapSqlParameterSource(),
                (rs, rowNum) ->
                        AliasEnrichment.newBuilder()
                                .setEntityId(rs.getString("tech_id"))
                                .setAliasText(Objects.toString(rs.getString("alias"), ""))
                                .setMatchPolicy(
                                        Objects.toString(
                                                rs.getString("match_policy"), "body_allowed"))
                                .setAliasKind(
                                        Objects.toString(rs.getString("alias_kind"), "unknown"))
                                .setSurfaceable(rs.getBoolean("surfaceable"))
                                .setAmbiguityScore(rs.getFloat("ambiguity_score"))
                                .build());
    }

    private List<Entity> loadMatchingEntities(String query) {
        String normalizedQuery = normalize(query);
        MapSqlParameterSource params = new MapSqlParameterSource();

        StringBuilder sql =
                new StringBuilder(
                        """
            SELECT
              t.id,
              t.name,
              t.description,
              COALESCE(t.quality_score, 0.0) AS quality_score,
              COALESCE(t.category_id, '') AS category_id,
              COALESCE(t.homepage_url, '') AS homepage_url,
              COALESCE(t.repository_url, '') AS repository_url,
              COALESCE(array_agg(DISTINCT a.alias ORDER BY a.alias) FILTER (WHERE a.alias IS NOT NULL), ARRAY[]::text[]) AS aliases
            FROM technology t
            LEFT JOIN technology_alias a ON a.tech_id = t.id
            WHERE t.suppressed_at IS NULL
            """);
        if (!normalizedQuery.isEmpty()) {
            sql.append(
                    """
              AND (lower(t.id) LIKE :pattern
              OR lower(t.name) LIKE :pattern
              OR lower(COALESCE(t.description, '')) LIKE :pattern
              OR lower(COALESCE(t.category_id, '')) LIKE :pattern
              OR EXISTS (
                SELECT 1
                FROM technology_alias a2
                WHERE a2.tech_id = t.id
                  AND lower(a2.alias) LIKE :pattern
              ))
            """);
            params.addValue("pattern", "%" + normalizedQuery + "%");
        }
        sql.append(
                """
            GROUP BY t.id, t.name, t.description, t.quality_score, t.category_id, t.homepage_url, t.repository_url
            ORDER BY COALESCE(t.quality_score, 0.0) DESC, t.name ASC, t.id ASC
            """);

        return jdbcTemplate.query(sql.toString(), params, this::mapRow);
    }

    @Override
    public Map<String, Double> similarityFromSeed(String seedId, List<String> candidateIds) {
        if (seedId == null || seedId.isEmpty() || candidateIds == null || candidateIds.isEmpty()) {
            return Map.of();
        }
        try {
            MapSqlParameterSource params = new MapSqlParameterSource();
            params.addValue("seed", seedId);
            // lower-casing the candidates keeps the IN match case-insensitive.
            List<String> normalizedCandidates =
                    candidateIds.stream().map(JdbcCatalogRepository::normalize).toList();
            params.addValue("candidates", normalizedCandidates);

            // pgvector cosine distance: `<=>` returns 1 - cosine_similarity for normalized
            // vectors. We flip to similarity in [0, 1] so higher = closer. Embeddings that
            // don't exist are dropped by the INNER JOIN.
            String sql =
                    """
                    SELECT te_c.tech_id AS tech_id,
                           GREATEST(0.0, LEAST(1.0,
                               1.0 - (te_s.embedding <=> te_c.embedding)
                           )) AS similarity
                    FROM technology_embedding te_s
                    JOIN technology_embedding te_c
                      ON te_c.tech_id != te_s.tech_id
                    WHERE lower(te_s.tech_id) = lower(:seed)
                      AND lower(te_c.tech_id) IN (:candidates)
                    """;

            Map<String, Double> out = new HashMap<>();
            jdbcTemplate.query(
                    sql,
                    params,
                    rs -> {
                        out.put(rs.getString("tech_id"), rs.getDouble("similarity"));
                    });
            return out;
        } catch (Exception e) {
            log.debug(
                    "similarityFromSeed failed for seed={}, candidates={}: {}",
                    seedId,
                    candidateIds.size(),
                    e.getMessage());
            return Map.of();
        }
    }

    @Override
    public List<EntitySimilarity> nearestEntities(float[] vector, int topK, float minSimilarity) {
        if (vector == null || vector.length == 0 || topK <= 0) {
            return List.of();
        }

        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("vec", serializeVector(vector));
        params.addValue("topK", topK);
        params.addValue("minSimilarity", minSimilarity);
        return jdbcTemplate.query(
                """
                SELECT tech_id,
                       GREATEST(0.0, LEAST(1.0,
                           1.0 - (embedding <=> CAST(:vec AS vector))
                       )) AS similarity
                FROM technology_embedding
                WHERE 1.0 - (embedding <=> CAST(:vec AS vector)) >= :minSimilarity
                ORDER BY embedding <=> CAST(:vec AS vector)
                LIMIT :topK
                """,
                params,
                (rs, rowNum) ->
                        EntitySimilarity.newBuilder()
                                .setEntityId(rs.getString("tech_id"))
                                .setSimilarity(rs.getFloat("similarity"))
                                .build());
    }

    private List<Entity> loadEntitiesByIds(List<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }

        MapSqlParameterSource params = new MapSqlParameterSource("ids", ids);
        return jdbcTemplate.query(
                """
        SELECT
          t.id,
          t.name,
          t.description,
          COALESCE(t.quality_score, 0.0) AS quality_score,
          COALESCE(t.category_id, '') AS category_id,
          COALESCE(t.homepage_url, '') AS homepage_url,
          COALESCE(t.repository_url, '') AS repository_url,
          COALESCE(array_agg(DISTINCT a.alias ORDER BY a.alias) FILTER (WHERE a.alias IS NOT NULL), ARRAY[]::text[]) AS aliases
        FROM technology t
        LEFT JOIN technology_alias a ON a.tech_id = t.id
        WHERE lower(t.id) IN (:ids)
          AND t.suppressed_at IS NULL
        GROUP BY t.id, t.name, t.description, t.quality_score, t.category_id, t.homepage_url, t.repository_url
        ORDER BY COALESCE(t.quality_score, 0.0) DESC, t.name ASC, t.id ASC
        """,
                params,
                this::mapRow);
    }

    private Entity mapRow(ResultSet rs, int rowNum) throws SQLException {
        String categoryId = Objects.toString(rs.getString("category_id"), "");
        Entity.Builder builder =
                Entity.newBuilder()
                        .setId(rs.getString("id"))
                        .setCanonicalName(firstNonBlank(rs.getString("name"), rs.getString("id")))
                        .setDescription(Objects.toString(rs.getString("description"), ""))
                        .setCategoryRef(CatalogFixtures.taxonomyRef(categoryId))
                        .setQualityScore(rs.getFloat("quality_score"))
                        .setHomepageUrl(Objects.toString(rs.getString("homepage_url"), ""))
                        .setRepositoryUrl(Objects.toString(rs.getString("repository_url"), ""))
                        .addAllAliases(readAliases(rs));
        return CatalogFixtures.mergeSeedDefaults(builder.build());
    }

    private static List<String> readAliases(ResultSet rs) throws SQLException {
        Array aliasesArray = rs.getArray("aliases");
        if (aliasesArray == null) {
            return List.of();
        }

        Object rawArray = aliasesArray.getArray();
        if (rawArray instanceof Object[] values) {
            List<String> aliases = new ArrayList<>(values.length);
            for (Object value : values) {
                if (value != null) {
                    aliases.add(value.toString());
                }
            }
            return aliases;
        }
        return List.of();
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second == null ? "" : second;
    }

    private static List<Float> parseVector(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        String trimmed = value.trim();
        if (trimmed.length() < 2
                || trimmed.charAt(0) != '['
                || trimmed.charAt(trimmed.length() - 1) != ']') {
            return List.of();
        }
        String body = trimmed.substring(1, trimmed.length() - 1).trim();
        if (body.isEmpty()) {
            return List.of();
        }
        String[] parts = body.split(",");
        List<Float> vector = new ArrayList<>(parts.length);
        for (String part : parts) {
            try {
                vector.add(Float.parseFloat(part.trim()));
            } catch (NumberFormatException ignored) {
                return List.of();
            }
        }
        return vector;
    }

    private static String serializeVector(float[] values) {
        StringBuilder builder = new StringBuilder(values.length * 8 + 2);
        builder.append('[');
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(Float.toString(values[i]));
        }
        builder.append(']');
        return builder.toString();
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
