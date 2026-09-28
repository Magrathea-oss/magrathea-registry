package dev.magrathea.registry.repositoryapplication;

/** Typed inspection failure for malformed or incomplete Pacman package content. */
public final class PacmanPackageInvalidException extends RuntimeException {

    public PacmanPackageInvalidException(String message) {
        super(message);
    }

    public PacmanPackageInvalidException(String message, Throwable cause) {
        super(message, cause);
    }
}
