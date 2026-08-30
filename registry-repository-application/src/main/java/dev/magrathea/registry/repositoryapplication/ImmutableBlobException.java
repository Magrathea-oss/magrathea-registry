package dev.magrathea.registry.repositoryapplication;

/**
 * Typed error raised when a write targets an already-stored immutable Blob.
 *
 * <p>An immutable document store addresses content by Native Path and never
 * overwrites an existing Blob; a write to an existing address is rejected
 * (REQ-MVN-001 rule: a release artifact is stored as an immutable Blob).</p>
 */
public final class ImmutableBlobException extends RuntimeException {

    public ImmutableBlobException(String message) {
        super(message);
    }
}
