package dev.magrathea.registry.repositoryapplication;

/**
 * Typed error raised when a reference publication targets an already-existing
 * Native Path (REQ-REF-001, REQ-MVN-001).
 *
 * <p>References are created if absent; a duplicate publication is rejected so
 * concurrent writers cannot both succeed. The message carries the relative
 * Native Path, never an absolute server filesystem path.</p>
 */
public final class ReferenceExistsException extends RuntimeException {

    public ReferenceExistsException(String message) {
        super(message);
    }
}
