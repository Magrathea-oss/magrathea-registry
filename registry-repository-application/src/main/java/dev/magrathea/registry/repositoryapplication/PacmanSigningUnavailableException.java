package dev.magrathea.registry.repositoryapplication;

/** Typed outbound-port failure when no usable Pacman package-signing authority exists. */
public final class PacmanSigningUnavailableException extends RuntimeException {

    private final String repositoryId;

    public PacmanSigningUnavailableException(String repositoryId) {
        super("Pacman package-signing authority is unavailable for Repository '"
            + repositoryId + "'");
        this.repositoryId = repositoryId;
    }

    public String repositoryId() {
        return repositoryId;
    }
}
