package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Mono;

/**
 * Exclusive application-port reservation for one canonical Pacman package identity.
 *
 * <p>The reservation spans the existing-candidate check, immutable Blob storage and candidate
 * recording. Implementations must retain exclusivity until {@link #release()} completes, including
 * when the reactive publication flow fails or is cancelled.</p>
 */
public interface PacmanReleaseCandidateReservation {

    /**
     * Finds the candidate retained for this reservation's package identity.
     *
     * @return the candidate, or an empty completion when none is retained
     */
    Mono<PacmanReleaseCandidate> findPackage();

    /**
     * Records a candidate for the reserved identity without allowing a competing Digest to replace
     * it.
     *
     * @param candidate candidate to retain
     * @return the retained candidate
     */
    Mono<PacmanReleaseCandidate> record(PacmanReleaseCandidate candidate);

    /** Releases the identity reservation. The operation is idempotent. */
    Mono<Void> release();
}
