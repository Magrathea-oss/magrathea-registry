package dev.magrathea.registry.application;

import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidate;

import java.util.Objects;

/**
 * Publication-level signing failure retaining the persisted package release candidate.
 *
 * <p>Only the public package identity, Registry-computed Digest and immutable candidate
 * identifier are carried to the HTTP boundary. No key identity or private key material is
 * exposed.</p>
 */
public final class PacmanPublicationSigningUnavailableException extends RuntimeException {

    private final PacmanReleaseCandidate releaseCandidate;

    public PacmanPublicationSigningUnavailableException(PacmanReleaseCandidate releaseCandidate,
            Throwable cause) {
        super(cause.getMessage(), cause);
        this.releaseCandidate = Objects.requireNonNull(releaseCandidate, "releaseCandidate");
    }

    public PacmanReleaseCandidate releaseCandidate() {
        return releaseCandidate;
    }
}
