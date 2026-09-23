package dev.magrathea.registry.repositoryapplication;

/**
 * The staged content of an Upload Session no longer exists (REQ-OCI-001).
 *
 * <p>Reported by {@link UploadStaging} when a session id has no staged resource: it was
 * never created, it was discarded after publication or cancellation, or its bytes were
 * reclaimed as an abandoned session. The application maps this to its own protocol
 * failure; it carries no HTTP status and no repository rule.</p>
 */
public class StagedUploadNotFoundException extends RuntimeException {

    public StagedUploadNotFoundException(String sessionId) {
        super("staged upload content is absent for session '" + sessionId + "'");
    }
}
