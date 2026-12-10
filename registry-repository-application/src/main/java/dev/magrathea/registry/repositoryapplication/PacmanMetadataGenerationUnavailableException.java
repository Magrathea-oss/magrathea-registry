package dev.magrathea.registry.repositoryapplication;

/** Typed fail-closed outcome for unavailable or invalid Pacman metadata generation. */
public final class PacmanMetadataGenerationUnavailableException extends RuntimeException {

    private final String repositoryId;

    public PacmanMetadataGenerationUnavailableException(String repositoryId) {
        super("Pacman repository metadata generation is unavailable for Repository '"
            + repositoryId + "'");
        this.repositoryId = repositoryId;
    }

    public PacmanMetadataGenerationUnavailableException(String repositoryId, Throwable cause) {
        super("Pacman repository metadata generation is unavailable for Repository '"
            + repositoryId + "'", cause);
        this.repositoryId = repositoryId;
    }

    public String repositoryId() {
        return repositoryId;
    }
}
