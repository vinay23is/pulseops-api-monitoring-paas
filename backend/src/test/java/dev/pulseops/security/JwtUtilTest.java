package dev.pulseops.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JwtUtilTest {

    @Test
    void missingSecretGivesEachInstanceItsOwnKey() {
        JwtUtil first = new JwtUtil("", 60_000);
        JwtUtil second = new JwtUtil("", 60_000);
        String token = first.generateToken("a@example.com");

        assertThat(first.isTokenValid(token)).isTrue();
        assertThat(second.isTokenValid(token)).isFalse();
    }

    @Test
    void configuredSecretIsSharedAcrossInstances() {
        String secret = "0123456789abcdef0123456789abcdef";
        String token = new JwtUtil(secret, 60_000).generateToken("a@example.com");
        assertThat(new JwtUtil(secret, 60_000).extractEmail(token)).isEqualTo("a@example.com");
    }
}
