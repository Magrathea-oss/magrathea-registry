package dev.magrathea.registry.application;

import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;

import java.util.Objects;

/**
 * Publication-level signing failure retaining only the already-inspected public package
 * identity. No key identity or private key material is carried to the HTTP boundary.
 */
public final class PacmanPublicationSigningUnavailableException extends RuntimeException {

    private final PacmanPackageIdentity packageIdentity;

    public PacmanPublicationSigningUnavailableException(PacmanPackageIdentity packageIdentity,
            Throwable cause) {
        super(cause.getMessage(), cause);
        this.packageIdentity = Objects.requireNonNull(packageIdentity, "packageIdentity");
    }

    public PacmanPackageIdentity packageIdentity() {
        return packageIdentity;
    }
}
