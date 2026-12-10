package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Cache;
import dev.magrathea.registry.domain.Profile;
import dev.magrathea.registry.domain.Upstream;

import java.util.List;

/**
 * Typed profile document produced by a {@link ProfileYamlParser}: a registry-domain
 * {@link Profile} plus the declared inheritance edges (parent profile ids), the
 * profile-carried {@link ProtocolBehavior}, the optional concrete-Repository
 * {@link RepositorySigningPolicy}, and the declared proxy {@link Upstream} and
 * {@link Cache}.
 *
 * <p>The registry-domain {@code Profile} record carries no inheritance
 * information, so the inheritance graph is carried here as an application contract
 * for acyclic-compilation validation. The {@link ProtocolBehavior} is the bundled
 * protocol rules (document suffixes, hosted publication mode and API capabilities)
 * declared by an abstract profile and selected by a concrete profile. A concrete profile may declare a
 * signing policy; omission is resolved to the fail-closed server default during
 * compilation. The {@link Upstream} and {@link Cache} are carried by a proxy profile;
 * hosted and group profiles carry {@code null} for both.</p>
 */
public record ProfileDocument(Profile profile, List<String> inherits, ProtocolBehavior protocol,
        RepositorySigningPolicy signingPolicy, Upstream upstream, Cache cache) {

    public ProfileDocument {
        if (profile == null) {
            throw new IllegalArgumentException("profile must not be null");
        }
        if (inherits == null) {
            throw new IllegalArgumentException("inherits must not be null");
        }
        inherits = List.copyOf(inherits);
        // protocol may be null for a concrete profile that inherits bundled behavior.
        // signingPolicy may be null in a parsed document; compilation resolves omission.
        // upstream/cache may be null for a non-proxy profile (hosted/group carry none).
    }
}
