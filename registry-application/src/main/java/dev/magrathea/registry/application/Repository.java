package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Cache;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.domain.Upstream;
import dev.magrathea.registry.repositoryapplication.ProtocolBehavior;
import dev.magrathea.registry.repositoryapplication.RepositorySigningPolicy;

/**
 * A Repository instantiated from a compiled Concrete Profile.
 *
 * <p>This is an application-level value representing the compilation outcome, not a
 * domain aggregate; a full Repository aggregate is a follow-up for {@code spec-driven}.
 * A Repository produced by compiling a Concrete Profile is mountable (REQ-PRO-001
 * scenario 2) and carries the {@link ProtocolBehavior} it selects from its bundled
 * abstract profile (REQ-MVN-001), including its executable API capabilities, and
 * its effective {@link RepositorySigningPolicy}.
 * A proxy Repository carries its declared {@link Upstream} and {@link Cache}; hosted and group
 * Repositories carry {@code null} for both.</p>
 */
public record Repository(String id, RepositoryKind kind, NativePath nativePath, ProtocolBehavior protocol,
        RepositorySigningPolicy signingPolicy, Upstream upstream, Cache cache) {

    public Repository {
        if (id == null) {
            throw new IllegalArgumentException("repository id must not be null");
        }
        if (kind == null) {
            throw new IllegalArgumentException("repository kind must not be null");
        }
        if (nativePath == null) {
            throw new IllegalArgumentException("repository native path must not be null");
        }
        if (protocol == null) {
            throw new IllegalArgumentException("repository protocol behavior must not be null");
        }
        if (signingPolicy == null) {
            throw new IllegalArgumentException("repository signing policy must not be null");
        }
        // upstream/cache may be null for a hosted/group Repository; a proxy
        // Repository's upstream/cache are validated by the mount policy at mount.
    }

    /**
     * A Repository is only ever instantiated from a Concrete Profile, which is always
     * mountable; abstract behavior bundles are never mounted.
     *
     * @return {@code true} (concrete-compiled repositories are mountable)
     */
    public boolean isMountable() {
        return true;
    }
}
