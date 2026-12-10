package dev.magrathea.registry.application;

/** A configured signing key change requires an explicit re-sign operation, not an ordinary upload retry. */
public final class PacmanSigningGenerationChangedException extends RuntimeException {

    private final String repositoryId;

    public PacmanSigningGenerationChangedException(String repositoryId) {
        super("Pacman signing generation changed for Repository '" + repositoryId
            + "'; an explicit re-sign operation is required");
        this.repositoryId = repositoryId;
    }

    public String repositoryId() {
        return repositoryId;
    }
}
