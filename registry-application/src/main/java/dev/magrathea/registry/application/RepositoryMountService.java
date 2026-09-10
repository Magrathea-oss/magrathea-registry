package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.ProxyMountOutcome;
import dev.magrathea.registry.domain.ProxyMountPolicy;
import dev.magrathea.registry.domain.RepositoryKind;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Application use case for mounting a compiled Repository into the Registry
 * (REQ-PRO-002).
 *
 * <p>This is the canonical mount boundary the Story BDD glue exercises. A proxy
 * Repository is mounted only when the domain {@link ProxyMountPolicy} accepts its
 * declared Upstream and Cache; a rejected proxy mount raises a typed
 * {@link MissingProxyDependenciesException} and is never mounted. Hosted and group
 * Repositories mount without the proxy policy. On a successful mount the Repository
 * is added to the registry state and returned as the mounted outcome.</p>
 *
 * <p>No domain rules live here: proxy acceptance/rejection is delegated to the
 * registry-domain {@link ProxyMountPolicy}, and the service holds only the registry
 * state it mounts into.</p>
 */
public final class RepositoryMountService {

    private final ProxyMountPolicy policy = new ProxyMountPolicy();
    private final Map<String, Repository> mounted = new HashMap<>();

    /**
     * Mounts a compiled Repository into the Registry.
     *
     * <p>For a proxy Repository the domain {@link ProxyMountPolicy} is applied:
     * a rejected proxy mount (missing Upstream and/or Cache) raises a typed
     * {@link MissingProxyDependenciesException} and the Repository is not mounted.
     * Hosted and group Repositories mount without the proxy policy.</p>
     *
     * @param repository the compiled Repository to mount
     * @return the mounted Repository (the mounted outcome)
     * @throws MissingProxyDependenciesException if the proxy mount is rejected
     */
    public Repository mount(Repository repository) {
        if (repository.kind() instanceof RepositoryKind.Proxy) {
            ProxyMountOutcome outcome = policy.evaluate(repository.upstream(), repository.cache());
            if (outcome instanceof ProxyMountOutcome.Rejected rejected) {
                throw new MissingProxyDependenciesException(rejected.missing());
            }
        }
        // A Repository name is globally unique in the Registry: a duplicate Mount
        // is rejected with a typed DuplicateMountException and the existing
        // Repository is kept (never silently overwritten). The uniqueness rule
        // applies to every kind (hosted, proxy, group); the proxy policy above
        // still applies first for proxy mounts.
        if (mounted.containsKey(repository.id())) {
            throw new DuplicateMountException(repository.id());
        }
        mounted.put(repository.id(), repository);
        return repository;
    }

    /**
     * Looks up a mounted Repository by its globally unique id.
     *
     * @param id the repository id
     * @return the {@link Repository} if mounted, else empty
     */
    public Optional<Repository> find(String id) {
        return Optional.ofNullable(mounted.get(id));
    }
}
