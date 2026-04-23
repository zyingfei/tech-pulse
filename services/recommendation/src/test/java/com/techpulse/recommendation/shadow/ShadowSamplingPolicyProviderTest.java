package com.techpulse.recommendation.shadow;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.Statement;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ShadowSamplingPolicyProviderTest {

    private JdbcTemplate jdbcTemplate;
    private ShadowSamplingPolicyProvider provider;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:shadow_policy_test_"
                        + System.nanoTime()
                        + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        try (Connection conn = ds.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    """
                    CREATE TABLE shadow_sampling_policy (
                        surface_scope TEXT NOT NULL,
                        model_family TEXT NOT NULL,
                        enabled BOOLEAN NOT NULL DEFAULT FALSE,
                        sample_rate DOUBLE PRECISION NOT NULL DEFAULT 0.0,
                        max_extra_latency_ms INTEGER NOT NULL DEFAULT 200,
                        updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (surface_scope, model_family)
                    )
                    """);
        }

        jdbcTemplate = new JdbcTemplate(ds);
        provider = new ShadowSamplingPolicyProvider(jdbcTemplate);
    }

    @Test
    void shouldSample_isDeterministicForSameRequestId() {
        insertPolicy(true, 0.5d, 250);

        boolean first = provider.shouldSample("browser_sidepanel", "browser_ranker", "req-123");
        boolean second = provider.shouldSample("browser_sidepanel", "browser_ranker", "req-123");

        assertThat(first).isEqualTo(second);
        assertThat(provider.isEnabled("browser_sidepanel", "browser_ranker")).isTrue();
        assertThat(provider.maxExtraLatencyMs("browser_sidepanel", "browser_ranker"))
                .isEqualTo(250);
    }

    @Test
    void shouldSample_approximatelyMatchesConfiguredRate() {
        insertPolicy(true, 0.05d, 200);

        int sampled = 0;
        for (int i = 0; i < 1000; i++) {
            if (provider.shouldSample("browser_sidepanel", "browser_ranker", "req-" + i)) {
                sampled++;
            }
        }

        assertThat(sampled).isBetween(30, 70);
    }

    @Test
    void zeroAndOneRatesAreExact() {
        insertPolicy(true, 0.0d, 200);
        assertThat(provider.shouldSample("browser_sidepanel", "browser_ranker", "req-1")).isFalse();

        jdbcTemplate.update("DELETE FROM shadow_sampling_policy");
        provider = new ShadowSamplingPolicyProvider(jdbcTemplate);
        insertPolicy(true, 1.0d, 200);
        assertThat(provider.shouldSample("browser_sidepanel", "browser_ranker", "req-1")).isTrue();
    }

    private void insertPolicy(boolean enabled, double sampleRate, int maxExtraLatencyMs) {
        jdbcTemplate.update(
                """
                INSERT INTO shadow_sampling_policy (
                    surface_scope, model_family, enabled, sample_rate, max_extra_latency_ms
                ) VALUES (?, ?, ?, ?, ?)
                """,
                "browser_sidepanel",
                "browser_ranker",
                enabled,
                sampleRate,
                maxExtraLatencyMs);
    }
}
