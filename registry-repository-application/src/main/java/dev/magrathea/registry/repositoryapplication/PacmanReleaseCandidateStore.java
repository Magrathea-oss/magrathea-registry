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
     * Finds the package candidate already retained for an inspected canonical identity.
     *
     * @param identity the canonical package identity to look up
     * @return a {@code Mono} resolving to the existing candidate, or completing empty (0..1)
     *         when the identity has no retained candidate
     */
    Mono<PacmanReleaseCandidate> findPackage(PacmanPackageIdentity identity);

    /**
     * Records one package release candidate idempotently.
     *
     * <p>Identical content resolves to the same candidate. The same canonical identity with a
     * different Digest fails with {@link PacmanReleaseCandidateConflictException} and neither
     * candidate is overwritten. A failed or cancelled stream must not be recorded; the caller
     * supplies only content whose Digest has already been computed and whose package identity
     * has been inspected.</p>
     *
     * @param candidate the immutable candidate to persist
     * @return a {@code Mono} resolving to the persisted candidate (0..1)
     */
    Mono<PacmanReleaseCandidate> record(PacmanReleaseCandidate candidate);
}
