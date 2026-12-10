package dev.magrathea.registry.application;

/** A competing release publication changed the expected current revision. */
public final class PacmanPublicationConflictException extends RuntimeException {

    private final String repositoryId;

    public PacmanPublicationConflictException(String repositoryId) {
        super("Pacman current release changed during publication for Repository '" + repositoryId + "'");
        this.repositoryId = repositoryId;
    }

    public String repositoryId() {
        return repositoryId;
    }
}
