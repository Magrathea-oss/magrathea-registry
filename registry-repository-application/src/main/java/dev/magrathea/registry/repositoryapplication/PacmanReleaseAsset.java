package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;

import java.util.Objects;

/** One immutable file exposed by a complete Pacman release set. */
public record PacmanReleaseAsset(NativePath path, Digest digest, long size) {

    public PacmanReleaseAsset {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(digest, "digest");
        if (size < 1L) {
            throw new IllegalArgumentException("release asset size must be positive");
        }
    }
}
