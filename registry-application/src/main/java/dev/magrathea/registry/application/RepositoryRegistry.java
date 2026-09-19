package dev.magrathea.registry.application;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Application registry of mounted repositories (REQ-PRO-002, REQ-MVN-001).
 *
 * <p>Holds the Repositories instantiated from compiled Concrete Profiles, keyed by
 * their globally unique id. The {@code HostedArtifactService} consults this
 * registry to gate repository existence before storing: an unconfigured repository
 * name is rejected, never accepted.</p>
 */
public final class RepositoryRegistry {

    private final Map<String, Repository> repositories;

    public RepositoryRegistry(List<Repository> repositories) {
        Map<String, Repository> byId = new HashMap<>();
        for (Repository repository : repositories) {
            byId.put(repository.id(), repository);
        }
        this.repositories = Map.copyOf(byId);
    }

    /**
     * Looks up a mounted repository by its globally unique id.
     *
     * @param id the repository id
     * @return the {@link Repository} if mounted, else empty
     */
    public Optional<Repository> find(String id) {
        return Optional.ofNullable(repositories.get(id));
    }

    /**
     * Returns the mounted repository ids in lexical order.
     *
     * @return the mounted ids, lexically ascending, without duplicates
     */
    public List<String> ids() {
        return repositories.keySet().stream().sorted().toList();
    }
}
