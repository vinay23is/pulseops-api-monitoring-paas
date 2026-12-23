package dev.pulseops.security;

import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.resolver.InetNameResolver;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Promise;
import lombok.RequiredArgsConstructor;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

/**
 * Resolves hostnames and drops addresses the policy forbids. The connection uses exactly the
 * address that was checked, so a hostname cannot pass the check and then resolve elsewhere.
 */
@RequiredArgsConstructor
public class PublicAddressResolverGroup extends AddressResolverGroup<InetSocketAddress> {

    private final OutboundAddressPolicy policy;

    @Override
    protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
        return new InetNameResolver(executor) {
            @Override
            protected void doResolve(String host, Promise<InetAddress> promise) {
                // JDK lookups block, so keep them off the event loop.
                Thread.startVirtualThread(() -> {
                    try {
                        promise.trySuccess(lookup(host).get(0));
                    } catch (Exception e) {
                        promise.tryFailure(e);
                    }
                });
            }

            @Override
            protected void doResolveAll(String host, Promise<List<InetAddress>> promise) {
                Thread.startVirtualThread(() -> {
                    try {
                        promise.trySuccess(lookup(host));
                    } catch (Exception e) {
                        promise.tryFailure(e);
                    }
                });
            }
        }.asAddressResolver();
    }

    private List<InetAddress> lookup(String host) throws UnknownHostException {
        List<InetAddress> allowed = Arrays.stream(InetAddress.getAllByName(host))
                .filter(policy::isAllowed)
                .toList();
        if (allowed.isEmpty()) {
            throw new UnknownHostException(host + " does not resolve to a public address");
        }
        return allowed;
    }
}
