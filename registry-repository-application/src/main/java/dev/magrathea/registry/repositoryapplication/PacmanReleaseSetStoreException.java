package dev.magrathea.registry.repositoryapplication;

/** Fail-closed storage or integrity error while resolving an immutable Pacman release set. */
public final class PacmanReleaseSetStoreException extends RuntimeException {

    private final String repositoryId;

    public PacmanReleaseSetStoreException(String repositoryId, String message) {
        super(message);
        this.repositoryId = repositoryId;
    }

    public PacmanReleaseSetStoreException(String repositoryId, String message, Throwable cause) {
        super(message, cause);
        this.repositoryId = repositoryId;
    }

    public String repositoryId() {
        return repositoryId;
    }
}
