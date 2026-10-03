package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.PacmanPublicationSigningUnavailableException;
import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidate;

/** Public, non-secret package identity accompanying a fail-closed signing outcome. */
public record PacmanPublicationError(String error, String message, String packageName,
        String packageVersion, String architecture, String nativePath, String packageDigest,
        String releaseCandidateId) {

    static PacmanPublicationError signingUnavailable(
            PacmanPublicationSigningUnavailableException failure) {
        PacmanReleaseCandidate candidate = failure.releaseCandidate();
        PacmanPackageIdentity identity = candidate.packageIdentity();
        return new PacmanPublicationError(
            "SIGNING_UNAVAILABLE",
            failure.getMessage(),
            identity.name(),
            identity.version(),
            identity.architecture(),
            identity.nativePath().toString(),
            "sha256:" + candidate.packageDigest().hex(),
            candidate.candidateId());
    }
}
