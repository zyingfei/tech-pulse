package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsQuery;
import com.techpulse.gateway.generated.types.DataFreshness;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * Exposes pipeline-freshness signals to the UI so users aren't confused when
 * recent-window charts look empty because the upstream data tail is old.
 *
 * <p>Two signals:
 *
 * <ul>
 *   <li>{@code lastPipelineRun} — MAX(feature_snapshot.created_at). When the pipeline last wrote
 *       a snapshot row.
 *   <li>{@code trendDataThrough} — MAX(trend_metric.timestamp) WHERE metric_type='hn_mentions'.
 *       How fresh the HN-sourced trend data itself is (can lag the pipeline run when the HF
 *       snapshot is stale).
 * </ul>
 *
 * <p>Any failure (missing DB, SQL error, null result) falls back to the epoch so the chip never
 * breaks the root Query.
 *
 * <p><b>Architectural note</b>: this datafetcher is the only place in the gateway that talks
 * directly to Postgres — every other datafetcher goes through a gRPC call to a backend service.
 * Pragmatic MVP choice (two trivial MAX queries don't warrant a new microservice round-trip), but
 * it does blur the "gateway only orchestrates" boundary. Follow-up: expose these two values via
 * {@code admin-service} (or a new {@code pipeline-status} service) and remove the JDBC dependency
 * from the gateway. Tracked as a non-blocking cleanup in the snapshot-vs-trend PR body; leaving
 * the TODO here so future maintainers see it in context.
 */
@DgsComponent
public class DataFreshnessDatafetcher {

    private static final Logger log = LoggerFactory.getLogger(DataFreshnessDatafetcher.class);
    private static final String EPOCH_ISO = "1970-01-01T00:00:00Z";

    private static final String LAST_PIPELINE_RUN_SQL =
            "SELECT MAX(created_at) FROM feature_snapshot";
    private static final String TREND_DATA_THROUGH_SQL =
            "SELECT MAX(timestamp) FROM trend_metric WHERE metric_type = 'hn_mentions'";

    private final NamedParameterJdbcTemplate jdbcTemplate;

    @Autowired
    public DataFreshnessDatafetcher(
            @Autowired(required = false) NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @DgsQuery(field = "dataFreshness")
    public DataFreshness dataFreshness() {
        DataFreshness result = new DataFreshness();
        result.setLastPipelineRun(queryIso(LAST_PIPELINE_RUN_SQL, "lastPipelineRun"));
        result.setTrendDataThrough(queryIso(TREND_DATA_THROUGH_SQL, "trendDataThrough"));
        return result;
    }

    private String queryIso(String sql, String label) {
        if (jdbcTemplate == null) {
            return EPOCH_ISO;
        }
        try {
            Timestamp ts =
                    jdbcTemplate.queryForObject(sql, Collections.emptyMap(), Timestamp.class);
            if (ts == null) {
                return EPOCH_ISO;
            }
            return Instant.ofEpochMilli(ts.getTime()).toString();
        } catch (RuntimeException ex) {
            log.warn("dataFreshness {} query failed, falling back to epoch: {}", label, ex.toString());
            return EPOCH_ISO;
        }
    }
}
