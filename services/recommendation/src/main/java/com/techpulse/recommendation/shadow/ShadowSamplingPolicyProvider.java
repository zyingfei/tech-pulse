package com.techpulse.recommendation.shadow;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class ShadowSamplingPolicyProvider {

    private static final Duration CACHE_TTL = Duration.ofSeconds(30);
    private static final Policy DEFAULT_POLICY = new Policy(false, 0.0d, 200);

    private final JdbcTemplate jdbcTemplate;
    private final ConcurrentHashMap<PolicyKey, CachedPolicy> cache = new ConcurrentHashMap<>();

    public ShadowSamplingPolicyProvider(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean isEnabled(String surfaceScope, String modelFamily) {
        return getPolicy(surfaceScope, modelFamily).enabled();
    }

    public boolean shouldSample(String surfaceScope, String modelFamily, String requestId) {
        Policy policy = getPolicy(surfaceScope, modelFamily);
        if (!policy.enabled() || requestId == null || requestId.isBlank()) {
            return false;
        }

        int threshold = (int) Math.round(policy.sampleRate() * 10_000);
        return Math.floorMod(hashRequestId(requestId), 10_000) < threshold;
    }

    public int maxExtraLatencyMs(String surfaceScope, String modelFamily) {
        return getPolicy(surfaceScope, modelFamily).maxExtraLatencyMs();
    }

    private Policy getPolicy(String surfaceScope, String modelFamily) {
        PolicyKey key = new PolicyKey(surfaceScope, modelFamily);
        long now = System.currentTimeMillis();
        CachedPolicy cached = cache.get(key);
        if (cached != null && !cached.isExpired(now)) {
            return cached.policy();
        }

        Policy policy = loadPolicy(key);
        cache.put(key, new CachedPolicy(now + CACHE_TTL.toMillis(), policy));
        return policy;
    }

    private Policy loadPolicy(PolicyKey key) {
        if (key.surfaceScope() == null
                || key.surfaceScope().isBlank()
                || key.modelFamily() == null
                || key.modelFamily().isBlank()) {
            return DEFAULT_POLICY;
        }

        List<Map<String, Object>> rows =
                jdbcTemplate.queryForList(
                        """
                        SELECT enabled, sample_rate, max_extra_latency_ms
                        FROM shadow_sampling_policy
                        WHERE surface_scope = ? AND model_family = ?
                        LIMIT 1
                        """,
                        key.surfaceScope(),
                        key.modelFamily());
        if (rows.isEmpty()) {
            return DEFAULT_POLICY;
        }

        Map<String, Object> row = rows.get(0);
        return new Policy(
                Boolean.TRUE.equals(row.get("enabled")),
                ((Number) row.get("sample_rate")).doubleValue(),
                ((Number) row.get("max_extra_latency_ms")).intValue());
    }

    private int hashRequestId(String requestId) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(requestId.getBytes(StandardCharsets.UTF_8));
            return ((digest[0] & 0xFF) << 24)
                    | ((digest[1] & 0xFF) << 16)
                    | ((digest[2] & 0xFF) << 8)
                    | (digest[3] & 0xFF);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to hash requestId for shadow sampling", e);
        }
    }

    private record Policy(boolean enabled, double sampleRate, int maxExtraLatencyMs) {}

    private record PolicyKey(String surfaceScope, String modelFamily) {}

    private record CachedPolicy(long expiresAtMillis, Policy policy) {
        private boolean isExpired(long nowMillis) {
            return nowMillis >= expiresAtMillis;
        }
    }
}
