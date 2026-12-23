package dev.pulseops.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Sliding-window limiter: a sorted set holds one entry per accepted request in the last minute.
 * Unlike a fixed per-minute counter, it cannot let through a double burst across a boundary.
 */
@Service
@RequiredArgsConstructor
public class RateLimiterService {

    private static final long WINDOW_MS = 60_000;

    /** Runs atomically in Redis and uses its clock, so all backend instances agree. */
    private static final RedisScript<Long> SCRIPT = RedisScript.of("""
            local time = redis.call('TIME')
            local now = time[1] * 1000 + math.floor(time[2] / 1000)
            local window = tonumber(ARGV[1])
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - window)
            if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[2]) then
              return 0
            end
            redis.call('ZADD', KEYS[1], now, ARGV[3])
            redis.call('PEXPIRE', KEYS[1], window)
            return 1
            """, Long.class);

    private final RedisTemplate<String, String> redisTemplate;

    @Value("${pulseops.rate-limit.requests-per-minute:60}")
    private int requestsPerMinute;

    public boolean isAllowed(String apiKeyPrefix) {
        Long allowed = redisTemplate.execute(SCRIPT, List.of("rate:sliding:" + apiKeyPrefix),
                String.valueOf(WINDOW_MS), String.valueOf(requestsPerMinute), UUID.randomUUID().toString());
        return allowed != null && allowed == 1;
    }
}
