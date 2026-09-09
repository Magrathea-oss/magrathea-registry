package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.MissingProxyDependencies;

/**
 * Typed rejection raised when a proxy Repository is mounted without a declared
 * Upstream and/or Cache (REQ-PRO-002).
 *
 * <p>Carries the domain {@link MissingProxyDependencies} error describing which
 * proxy dependencies are absent. The mount boundary ({@link RepositoryMountService})
 * surfaces this typed error instead of mounting the proxy Repository; the inbound
 * adapter maps it to a client-visible rejection rather than escaping as an internal
 * error.</p>
 */
public final class MissingProxyDependenciesException extends RuntimeException {

    private final MissingProxyDependencies missing;

    public MissingProxyDependenciesException(MissingProxyDependencies missing) {
        super("proxy repository mount rejected: missing declared upstream and/or cache");
        if (missing == null) {
            throw new IllegalArgumentException("missing-dependencies error must not be null");
        }
        this.missing = missing;
    }

    /**
     * The typed domain error naming which proxy dependencies are absent.
     *
     * @return the {@link MissingProxyDependencies} error
     */
    public MissingProxyDependencies missing() {
        return missing;
    }
}
