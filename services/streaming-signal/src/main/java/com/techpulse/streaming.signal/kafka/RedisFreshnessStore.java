package com.techpulse.streaming.signal.kafka;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Redis-backed implementation of FreshnessStore. */
@Component
public class RedisFreshnessStore implements FreshnessStore {
    private final StringRedisTemplate redis;

    public RedisFreshnessStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void incrementZScore(String key, String member, double delta) {
        redis.opsForZSet().incrementScore(key, member, delta);
    }

    @Override
    public void incrementHash(String key, String field, long delta) {
        redis.opsForHash().increment(key, field, delta);
    }

    @Override
    public void expire(String key, Duration ttl) {
        redis.expire(key, ttl);
    }
}
