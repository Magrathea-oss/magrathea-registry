package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Mono;

/**
 * Application port for immutable package release candidates (REQ-PAC-001, ADR 013).
 *
 * <p>The candidate survives a later signing or release-generation failure so the Registry
 * does not lose validated content and can reuse the same candidate on an idempotent retry.
 * Recording a candidate is not Publication: no Reference, database, file list or current
 * pointer becomes visible.</p>
 */
public interface PacmanReleaseCandidateStore {

    /**
     * Acquires an exclusive reservation for an inspected canonical package identity.
     *
     * <p>The reservation must remain exclusive across candidate lookup, Blob persistence and
     * candidate recording, so concurrent conflicting submissions cannot retain losing Blob
     * content or replace the identity index.</p>
     *
     * @param identity the canonical package identity to reserve
     * @return a reservation that must be released on success, failure or cancellation
     */
    Mono<PacmanReleaseCandidateReservation> reserve(String repositoryId,
            PacmanPackageIdentity identity);
}
