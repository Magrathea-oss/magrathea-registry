package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;

import java.nio.ByteBuffer;
import java.util.Objects;
import reactor.core.publisher.Flux;

/** Immutable streamed package input used to build Pacman repository metadata. */
public record PacmanPackageSource(PacmanPackageIdentity identity, Digest digest,
        long size, Flux<ByteBuffer> content) {

    public PacmanPackageSource {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(digest, "digest");
        Objects.requireNonNull(content, "content");
        if (size < 0L) {
            throw new IllegalArgumentException("package size must not be negative");
        }
    }
}
