package com.techpulse.streaming.signal.kafka;

import java.time.Duration;

/**
 * Thin abstraction over Redis operations used by the streaming consumer. Extracted to allow easy
 * unit-testing without mocking the full Redis template hierarchy.
 */
public interface FreshnessStore {
    void incrementZScore(String key, String member, double delta);

    void incrementHash(String key, String field, long delta);

    void expire(String key, Duration ttl);
}
