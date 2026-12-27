package com.tomato;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Fixed one-minute window in Redis, shared by all instances. */
@Component
class RateLimiter {
    private final StringRedisTemplate redis;

    RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void check(String bucket, int maxPerMinute) {
        String key = "rl:" + bucket + ":" + System.currentTimeMillis() / 60_000;
        Long hits = redis.opsForValue().increment(key);
        redis.expire(key, Duration.ofSeconds(61));
        if (hits != null && hits > maxPerMinute) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many requests");
        }
    }
}
