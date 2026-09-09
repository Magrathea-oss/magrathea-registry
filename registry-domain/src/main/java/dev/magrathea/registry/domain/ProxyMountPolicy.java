package dev.magrathea.registry.domain;

/**
 * Decides whether a proxy repository may be mounted.
 *
 * <p>A proxy mount requires both a declared upstream repository and a declared
 * cache. When either is absent the mount is rejected with a typed
 * {@link MissingProxyDependencies} error identifying the missing dependencies.
 */
public final class ProxyMountPolicy {

    public ProxyMountOutcome evaluate(Upstream upstream, Cache cache) {
        boolean missingUpstream = upstream == null;
        boolean missingCache = cache == null;
        if (missingUpstream || missingCache) {
            return new ProxyMountOutcome.Rejected(
                    new MissingProxyDependencies(missingUpstream, missingCache));
        }
        return new ProxyMountOutcome.Mounted(upstream, cache);
    }
}
