package dev.magrathea.registry.application;

/**
 * Typed error raised when an artifact operation targets an unconfigured repository
 * name (REQ-MVN-001).
 *
 * <p>An unconfigured repository is rejected (404/409), never accepted with 201.
 * The message carries the repository id, not an absolute filesystem path.</p>
 */
public final class RepositoryNotFoundException extends RuntimeException {

    public RepositoryNotFoundException(String repositoryId) {
        super("repository '" + repositoryId + "' is not configured");
    }
}
