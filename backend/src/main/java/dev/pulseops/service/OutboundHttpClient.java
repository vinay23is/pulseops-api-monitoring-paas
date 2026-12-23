package dev.pulseops.service;

import dev.pulseops.security.OutboundAddressPolicy;
import dev.pulseops.security.PublicAddressResolverGroup;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClient.RequestHeadersSpec;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;
import java.util.concurrent.TimeoutException;

/**
 * The only way the backend calls user-supplied URLs. Every status code is a normal result here
 * (a monitor may expect a 404), redirects are not followed, and the caller sets the timeout.
 */
@Component
public class OutboundHttpClient {

    private static final int MAX_ERROR_LENGTH = 250;

    private final OutboundAddressPolicy addressPolicy;
    private final WebClient webClient;

    public OutboundHttpClient(OutboundAddressPolicy addressPolicy) {
        this.addressPolicy = addressPolicy;
        this.webClient = WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(
                        HttpClient.create().resolver(new PublicAddressResolverGroup(addressPolicy))))
                .build();
    }

    public int send(HttpMethod method, String url, Duration timeout) {
        return statusOf(webClient.method(method).uri(addressPolicy.validateUrl(url)), timeout);
    }

    public int postJson(String url, Object body, Duration timeout) {
        return statusOf(webClient.post().uri(addressPolicy.validateUrl(url)).bodyValue(body), timeout);
    }

    private int statusOf(RequestHeadersSpec<?> request, Duration timeout) {
        Integer status = request
                .exchangeToMono(response -> response.releaseBody().thenReturn(response.statusCode().value()))
                .timeout(timeout)
                .block();
        if (status == null) throw new IllegalStateException("No response");
        return status;
    }

    /** A short error description that fits the database columns it is stored in. */
    public static String describe(Throwable error) {
        Throwable cause = error.getCause() != null ? error.getCause() : error;
        String text = cause instanceof TimeoutException
                ? "Timed out"
                : cause.getClass().getSimpleName() + ": " + cause.getMessage();
        return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) : text;
    }
}
