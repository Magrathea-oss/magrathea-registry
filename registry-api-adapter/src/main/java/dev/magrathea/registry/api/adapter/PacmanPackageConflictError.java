package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidate;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateConflictException;

/** Public, non-secret identity conflict accompanying a rejected package candidate. */
public record PacmanPackageConflictError(String error, String message, String packageName,
        String packageVersion, String architecture, String nativePath, String packageDigest,
        String existingPackageDigest, String releaseCandidateId) {

    static PacmanPackageConflictError from(PacmanReleaseCandidateConflictException failure) {
        PacmanReleaseCandidate existing = failure.existingCandidate();
        PacmanPackageIdentity identity = existing.packageIdentity();
        return new PacmanPackageConflictError(
            "PACKAGE_CONFLICT",
            failure.getMessage(),
            identity.name(),
            identity.version(),
            identity.architecture(),
            identity.nativePath().toString(),
            "sha256:" + failure.rejectedDigest().hex(),
            existing.candidateId(),
            existing.candidateId());
    }
}
