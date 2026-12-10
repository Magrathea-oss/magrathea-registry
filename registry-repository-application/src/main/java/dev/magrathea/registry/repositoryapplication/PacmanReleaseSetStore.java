package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import reactor.core.publisher.Mono;

import java.util.Optional;

/** Durable immutable Pacman release documents plus their conditional current pointer. */
public interface PacmanReleaseSetStore {

    /** Returns the current release, or {@code Optional.empty()} before first publication. */
    Mono<Optional<PacmanCurrentRelease>> current(String repositoryId);

    /** Reads one immutable release document by revision for rollback or audit. */
    Mono<Optional<PacmanReleaseSet>> readRevision(String repositoryId, Digest revision);

    /**
     * Persists an immutable release document and atomically switches the current pointer if its
     * revision still equals {@code expectedRevision}; empty means the pointer must be absent.
     *
     * @return the content revision of the stored release document
     */
    Mono<Digest> publishConditional(String repositoryId, Optional<Digest> expectedRevision,
            PacmanReleaseSet releaseSet);
}
