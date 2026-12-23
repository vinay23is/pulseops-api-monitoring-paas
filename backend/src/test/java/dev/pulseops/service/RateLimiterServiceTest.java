package dev.pulseops.service;

import dev.pulseops.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimiterServiceTest extends IntegrationTest {

    @Autowired RateLimiterService rateLimiter;
    @Autowired StringRedisTemplate redis;

    @Test
    void allowsSixtyRequestsThenBlocks() {
        String key = UUID.randomUUID().toString();
        for (int i = 0; i < 60; i++) assertThat(rateLimiter.isAllowed(key)).isTrue();
        assertThat(rateLimiter.isAllowed(key)).isFalse();
        assertThat(rateLimiter.isAllowed("other-" + key)).isTrue();
    }

    @Test
    void countsOnlyTheLastSixtySeconds() {
        String key = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        for (int i = 0; i < 59; i++) redis.opsForZSet().add("rate:sliding:" + key, "recent" + i, now - 30_000);
        redis.opsForZSet().add("rate:sliding:" + key, "expired", now - 61_000);

        assertThat(rateLimiter.isAllowed(key)).isTrue();
        assertThat(rateLimiter.isAllowed(key)).isFalse();
    }
}
