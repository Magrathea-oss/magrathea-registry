package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;

import java.util.Objects;

/**
 * A package submission has the canonical identity of an already retained release candidate
 * but a different Registry-computed Digest (REQ-PAC-001, ADR 013).
 *
 * <p>The conflict is public: it carries only the existing candidate identity and Digest plus the
 * rejected Digest. It never overwrites the retained candidate or publishes either content.</p>
 */
public final class PacmanReleaseCandidateConflictException extends RuntimeException {

    private final PacmanReleaseCandidate existingCandidate;
    private final Digest rejectedDigest;

    public PacmanReleaseCandidateConflictException(PacmanReleaseCandidate existingCandidate,
            Digest rejectedDigest) {
        super("package identity " + existingCandidate.packageIdentity().canonicalFilename()
            + " already has release candidate sha256:" + existingCandidate.packageDigest().hex()
            + ", rejected digest sha256:" + rejectedDigest.hex());
        this.existingCandidate = Objects.requireNonNull(existingCandidate, "existingCandidate");
        this.rejectedDigest = Objects.requireNonNull(rejectedDigest, "rejectedDigest");
    }

    public PacmanReleaseCandidate existingCandidate() {
        return existingCandidate;
    }

    public Digest rejectedDigest() {
        return rejectedDigest;
    }
}
