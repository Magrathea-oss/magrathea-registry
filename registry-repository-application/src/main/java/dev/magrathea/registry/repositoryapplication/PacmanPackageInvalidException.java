package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;

/** Typed inspection failure for malformed or incomplete Pacman package content. */
public final class PacmanPackageInvalidException extends RuntimeException {

    private final Digest packageDigest;

    public PacmanPackageInvalidException(String message) {
        super(message);
        this.packageDigest = null;
    }

    public PacmanPackageInvalidException(String message, Throwable cause) {
        super(message, cause);
        this.packageDigest = null;
    }

    public PacmanPackageInvalidException(String message, Digest packageDigest, Throwable cause) {
        super(message, cause);
        this.packageDigest = packageDigest;
    }

    /**
     * Digest of the submitted bytes when the caller already computed it before inspection.
     * It is null for a failure raised outside the package-only publication sequence.
     */
    public Digest packageDigest() {
        return packageDigest;
    }
}
