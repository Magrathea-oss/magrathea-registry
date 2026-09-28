package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;

import java.util.Objects;

/**
 * Publication-level signing failure retaining only the public package identity and
 * Registry-computed Digest. No key identity or private key material is carried to the
 * HTTP boundary.
 */
public final class PacmanPublicationSigningUnavailableException extends RuntimeException {

    private final PacmanPackageIdentity packageIdentity;
    private final Digest packageDigest;

    public PacmanPublicationSigningUnavailableException(PacmanPackageIdentity packageIdentity,
            Digest packageDigest, Throwable cause) {
        super(cause.getMessage(), cause);
        this.packageIdentity = Objects.requireNonNull(packageIdentity, "packageIdentity");
        this.packageDigest = Objects.requireNonNull(packageDigest, "packageDigest");
    }

    public PacmanPackageIdentity packageIdentity() {
        return packageIdentity;
    }

    public Digest packageDigest() {
        return packageDigest;
    }
}
