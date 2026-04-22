package com.techpulse.gateway.datafetchers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.techpulse.gateway.generated.types.DataFreshness;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class DataFreshnessDatafetcherTest {

    private static final String EPOCH_ISO = "1970-01-01T00:00:00Z";
    private static final String LAST_PIPELINE_RUN_SQL =
            "SELECT MAX(created_at) FROM feature_snapshot";
    private static final String TREND_DATA_THROUGH_SQL =
            "SELECT MAX(timestamp) FROM trend_metric WHERE metric_type = 'hn_mentions'";

    @Test
    void bothQueriesReturnNonNullMapsToIsoStrings() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Instant runAt = Instant.parse("2026-04-20T12:00:00Z");
        Instant trendAt = Instant.parse("2023-06-05T00:00:00Z");
        when(jdbc.queryForObject(eq(LAST_PIPELINE_RUN_SQL), any(Map.class), eq(Timestamp.class)))
                .thenReturn(Timestamp.from(runAt));
        when(jdbc.queryForObject(eq(TREND_DATA_THROUGH_SQL), any(Map.class), eq(Timestamp.class)))
                .thenReturn(Timestamp.from(trendAt));

        DataFreshness result = new DataFreshnessDatafetcher(jdbc).dataFreshness();

        assertThat(result.getLastPipelineRun()).isEqualTo(runAt.toString());
        assertThat(result.getTrendDataThrough()).isEqualTo(trendAt.toString());
    }

    @Test
    void bothQueriesReturnNullFallsBackToEpoch() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), any(Map.class), eq(Timestamp.class))).thenReturn(null);

        DataFreshness result = new DataFreshnessDatafetcher(jdbc).dataFreshness();

        assertThat(result.getLastPipelineRun()).isEqualTo(EPOCH_ISO);
        assertThat(result.getTrendDataThrough()).isEqualTo(EPOCH_ISO);
    }

    @Test
    void sqlThrowFallsBackToEpochNoExceptionPropagates() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), any(Map.class), eq(Timestamp.class)))
                .thenThrow(new RuntimeException("table missing"));

        DataFreshness result = new DataFreshnessDatafetcher(jdbc).dataFreshness();

        assertThat(result.getLastPipelineRun()).isEqualTo(EPOCH_ISO);
        assertThat(result.getTrendDataThrough()).isEqualTo(EPOCH_ISO);
    }

    @Test
    void nullJdbcTemplateFallsBackToEpoch() {
        // Covers the @Autowired(required = false) branch when no DataSource is wired.
        DataFreshness result = new DataFreshnessDatafetcher(null).dataFreshness();

        assertThat(result.getLastPipelineRun()).isEqualTo(EPOCH_ISO);
        assertThat(result.getTrendDataThrough()).isEqualTo(EPOCH_ISO);
    }
}
