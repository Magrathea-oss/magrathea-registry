package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Profile;

import java.util.List;

/**
 * Typed profile document produced by a {@link ProfileYamlParser}: a registry-domain
 * {@link Profile} plus the declared inheritance edges (parent profile ids) and the
 * profile-carried {@link ProtocolBehavior}.
 *
 * <p>The registry-domain {@code Profile} record carries no inheritance
 * information, so the inheritance graph is carried here as an application contract
 * for acyclic-compilation validation. The {@link ProtocolBehavior} is the bundled
 * protocol rules (checksum sidecar and metadata suffixes) declared by an abstract
 * profile and selected by a concrete profile.</p>
 */
public record ProfileDocument(Profile profile, List<String> inherits, ProtocolBehavior protocol) {

    public ProfileDocument {
        if (profile == null) {
            throw new IllegalArgumentException("profile must not be null");
        }
        if (inherits == null) {
            throw new IllegalArgumentException("inherits must not be null");
        }
        inherits = List.copyOf(inherits);
        // protocol may be null for a concrete profile that inherits bundled behavior
    }
}
