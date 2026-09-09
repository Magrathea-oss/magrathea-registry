package dev.magrathea.registry.domain;

/**
 * The outcome of evaluating whether a proxy repository may be mounted.
 *
 * <p>A proxy mount is accepted only when both the upstream repository and the
 * cache are declared. Otherwise the mount is rejected and the rejection carries
 * a typed {@link MissingProxyDependencies} error describing which dependencies
 * are absent.
 */
public sealed interface ProxyMountOutcome
        permits ProxyMountOutcome.Mounted, ProxyMountOutcome.Rejected {

    record Mounted(Upstream upstream, Cache cache) implements ProxyMountOutcome {
        public Mounted {
            if (upstream == null) {
                throw new IllegalArgumentException("mounted upstream must not be null");
            }
            if (cache == null) {
                throw new IllegalArgumentException("mounted cache must not be null");
            }
        }
    }

    record Rejected(MissingProxyDependencies missing) implements ProxyMountOutcome {
        public Rejected {
            if (missing == null) {
                throw new IllegalArgumentException("rejection must carry a missing-dependencies error");
            }
        }
    }
}
