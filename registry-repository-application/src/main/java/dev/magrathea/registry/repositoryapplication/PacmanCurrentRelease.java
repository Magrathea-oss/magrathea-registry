package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;

import java.util.Objects;

/** Current-state view combining the pointer revision and its immutable release document. */
public record PacmanCurrentRelease(Digest revision, PacmanReleaseSet releaseSet) {

    public PacmanCurrentRelease {
        Objects.requireNonNull(revision, "revision");
        Objects.requireNonNull(releaseSet, "releaseSet");
    }
}
