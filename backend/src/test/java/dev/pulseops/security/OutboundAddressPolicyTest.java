package dev.pulseops.security;

import dev.pulseops.service.OutboundHttpClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;

import java.net.InetAddress;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutboundAddressPolicyTest {

    final OutboundAddressPolicy policy = new OutboundAddressPolicy(false);

    @ParameterizedTest
    @ValueSource(strings = {
            "http://localhost:8080", "http://127.0.0.1", "http://10.0.0.5", "http://172.16.0.1",
            "http://192.168.1.1", "http://169.254.169.254/latest/meta-data", "http://100.64.0.1",
            "http://0.0.0.0", "http://[::1]", "http://[fd00::1]", "http://[fe80::1]",
            "http://[::ffff:127.0.0.1]", "http://[2002:7f00:1::]", "http://[64:ff9b::7f00:1]",
            "ftp://example.com", "file:///etc/passwd", "example.com", "http://user:pw@example.com", "http://a b"
    })
    void rejects(String url) {
        assertThatThrownBy(() -> policy.validateUrl(url)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://example.com/health?a=b", "http://8.8.8.8", "HTTPS://example.com",
            "http://172.32.0.1", "http://[2606:4700::1111]"
    })
    void accepts(String url) {
        assertThatCode(() -> policy.validateUrl(url)).doesNotThrowAnyException();
    }

    /** These get past the URL check as ordinary hostnames and must be stopped when resolved. */
    @ParameterizedTest
    @ValueSource(strings = {"http://localhost.:1/", "http://2130706433:1/"})
    void clientRefusesHostnamesThatResolveToPrivateAddresses(String url) {
        assertThatThrownBy(() -> new OutboundHttpClient(policy).send(HttpMethod.GET, url, Duration.ofSeconds(5)))
                .satisfies(e -> assertThat(OutboundHttpClient.describe(e))
                        .containsAnyOf("does not resolve to a public address", "valid host"));
    }

    @Test
    void privateTargetsCanBeAllowedForLocalDevelopment() throws Exception {
        OutboundAddressPolicy local = new OutboundAddressPolicy(true);
        assertThatCode(() -> local.validateUrl("http://localhost:8080")).doesNotThrowAnyException();
        assertThat(local.isAllowed(InetAddress.getByName("127.0.0.1"))).isTrue();
    }
}
