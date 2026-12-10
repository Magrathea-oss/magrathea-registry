package dev.magrathea.registry.repositoryapplication;

import java.nio.ByteBuffer;
import java.util.Objects;
import reactor.core.publisher.Flux;

/** Cold streamed database and file-list output for one Pacman client architecture. */
public record PacmanArchitectureMetadata(String architecture,
        Flux<ByteBuffer> database, long databaseSize,
        Flux<ByteBuffer> fileListing, long fileListingSize) {

    public PacmanArchitectureMetadata {
        if (architecture == null || architecture.isBlank()) {
            throw new IllegalArgumentException("architecture must not be blank");
        }
        Objects.requireNonNull(database, "database");
        Objects.requireNonNull(fileListing, "fileListing");
        if (databaseSize < 0L || fileListingSize < 0L) {
            throw new IllegalArgumentException("generated metadata sizes must not be negative");
        }
    }
}
