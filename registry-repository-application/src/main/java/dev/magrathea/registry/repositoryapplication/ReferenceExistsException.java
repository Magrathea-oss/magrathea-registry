package dev.magrathea.registry.repositoryapplication;

/**
 * Typed error raised when a reference publication targets an existing Native
 * Path whose current revision differs from the published Digest (REQ-REF-001,
 * REQ-MVN-001).
 *
 * <p>References are created if absent. Re-publishing an identical Digest at the
 * same Native Path is idempotent (no-op success); only a stale/different
 * revision is rejected with this error so concurrent writers cannot both
 * change the same reference. The message carries the relative Native Path,
 * never an absolute server filesystem path.</p>
 */
public final class ReferenceExistsException extends RuntimeException {

    public ReferenceExistsException(String message) {
        super(message);
    }
}
