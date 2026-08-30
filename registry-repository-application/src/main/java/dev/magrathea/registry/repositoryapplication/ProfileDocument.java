package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Profile;

import java.util.List;

/**
 * Typed profile document produced by a {@link ProfileYamlParser}: a registry-domain
 * {@link Profile} plus the declared inheritance edges (parent profile ids).
 *
 * <p>The registry-domain {@code Profile} record carries no inheritance information,
 * so the inheritance graph is carried here as an application contract for
 * acyclic-compilation validation.</p>
 */
public record ProfileDocument(Profile profile, List<String> inherits) {

    public ProfileDocument {
        if (profile == null) {
            throw new IllegalArgumentException("profile must not be null");
        }
        if (inherits == null) {
            throw new IllegalArgumentException("inherits must not be null");
        }
        inherits = List.copyOf(inherits);
    }
}
