package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Objects;

/**
 * Generated Pacman metadata streams and the cleanup action for their temporary backing store.
 * Callers must run {@link #cleanup()} after consuming the cold streams, including on failure
 * or cancellation.
 */
public record PacmanGeneratedMetadata(List<PacmanArchitectureMetadata> architectures,
        Mono<Void> cleanup) {

    public PacmanGeneratedMetadata {
        architectures = List.copyOf(Objects.requireNonNull(architectures, "architectures"));
        if (architectures.isEmpty()) {
            throw new IllegalArgumentException("generated metadata must contain an architecture");
        }
        Objects.requireNonNull(cleanup, "cleanup");
    }
}
