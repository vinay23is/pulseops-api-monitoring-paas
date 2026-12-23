package dev.pulseops.security;

import io.netty.util.NetUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Decides which addresses user-supplied URLs (monitors and webhooks) may reach, so they cannot
 * be used to probe the backend's own network or cloud metadata endpoints (SSRF).
 *
 * <p>{@link #validateUrl} rejects bad URLs and IP literals up front. Hostnames are checked by
 * {@link PublicAddressResolverGroup} at connect time, which also covers DNS that changes later.
 */
@Component
public class OutboundAddressPolicy {

    private final boolean allowPrivateTargets;

    public OutboundAddressPolicy(
            @Value("${pulseops.monitor.allow-private-targets:false}") boolean allowPrivateTargets) {
        this.allowPrivateTargets = allowPrivateTargets;
    }

    /** Returns the parsed URL, or throws IllegalArgumentException (HTTP 400) if it is not allowed. */
    public URI validateUrl(String url) {
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("URL must start with http:// or https://");
        }
        if (uri.getHost() == null || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("URL must have a valid host and no embedded credentials");
        }

        String host = uri.getHost().toLowerCase(Locale.ROOT);
        byte[] literal = NetUtil.createByteArrayFromIpAddressString(host);
        if (host.equals("localhost") && !allowPrivateTargets || literal != null && !isAllowed(toAddress(literal))) {
            throw new IllegalArgumentException("URL must point to a public address");
        }
        return uri;
    }

    public boolean isAllowed(InetAddress address) {
        return allowPrivateTargets || isPublic(address);
    }

    private static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] b = address.getAddress();
        int b0 = b[0] & 0xff;
        int b1 = b[1] & 0xff;
        if (b.length == 4) {
            return b0 != 0                                      // 0.0.0.0/8
                    && !(b0 == 100 && b1 >= 64 && b1 <= 127)    // 100.64.0.0/10, carrier-grade NAT
                    && !(b0 == 192 && b1 == 0 && b[2] == 0)     // 192.0.0.0/24
                    && !(b0 == 198 && (b1 == 18 || b1 == 19))   // 198.18.0.0/15, benchmarking
                    && b0 < 240;                                // reserved and broadcast
        }
        // Only 2000::/3 is global unicast; that excludes fc00::/7 and NAT64. 6to4 (2002::/16)
        // is excluded as well because it can embed a private IPv4 address.
        return (b0 & 0xe0) == 0x20 && !(b0 == 0x20 && b1 == 0x02);
    }

    private static InetAddress toAddress(byte[] literal) {
        try {
            return InetAddress.getByAddress(literal);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("Invalid URL");
        }
    }
}
