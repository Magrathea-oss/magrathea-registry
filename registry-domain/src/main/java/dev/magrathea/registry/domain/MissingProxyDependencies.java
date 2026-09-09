package dev.magrathea.registry.domain;

/**
 * The typed error describing which proxy dependencies are missing for a mount.
 *
 * <p>A proxy repository requires both a declared upstream and a declared cache.
 * At least one of {@link #missingUpstream()} or {@link #missingCache()} is always
 * {@code true}.
 */
public record MissingProxyDependencies(boolean missingUpstream, boolean missingCache) {
    public MissingProxyDependencies {
        if (!missingUpstream && !missingCache) {
            throw new IllegalArgumentException("at least one proxy dependency must be missing");
        }
    }
}
