package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;

import java.util.Objects;

/**
 * An immutable candidate containing one inspected Pacman package and its Registry-computed
 * Digest (REQ-PAC-001, ADR 013).
 *
 * <p>This is a current-state storage record, not a published release set or aggregate.
 * Its identifier is the package Digest address, so an identical package submission reuses
 * the same candidate. The candidate deliberately carries no signature, database, file list
 * or current-pointer state; those remain later publication slices.</p>
 */
public record PacmanReleaseCandidate(Digest packageDigest, PacmanPackageIdentity packageIdentity,
        long packageSize) {

    public PacmanReleaseCandidate {
        Objects.requireNonNull(packageDigest, "packageDigest");
        Objects.requireNonNull(packageIdentity, "packageIdentity");
        if (packageSize < 0L) {
            throw new IllegalArgumentException("packageSize must not be negative");
        }
    }

    /**
     * Returns the content-addressed identifier of this candidate.
     *
     * @return the canonical SHA-256 Digest address of the staged package bytes
     */
    public String candidateId() {
        return "sha256:" + packageDigest.hex();
    }
}
