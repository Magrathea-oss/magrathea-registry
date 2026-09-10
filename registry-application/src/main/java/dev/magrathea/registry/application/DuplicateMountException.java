package dev.magrathea.registry.application;

/**
 * Typed rejection raised when a Repository is mounted under a name that is
 * already mounted in the Registry (REQ-PRO-002).
 *
 * <p>Carries the duplicate repository id. The mount boundary
 * ({@link RepositoryMountService}) surfaces this typed error instead of silently
 * overwriting the existing Repository; the inbound adapter maps it to a
 * client-visible rejection rather than escaping as an internal error.</p>
 */
public final class DuplicateMountException extends RuntimeException {

    private final String duplicateId;

    public DuplicateMountException(String duplicateId) {
        super("duplicate repository mount rejected: name '" + duplicateId + "' is already mounted");
        if (duplicateId == null) {
            throw new IllegalArgumentException("duplicate repository id must not be null");
        }
        this.duplicateId = duplicateId;
    }

    /**
     * The duplicate repository id that was rejected.
     *
     * @return the duplicate id
     */
    public String duplicateId() {
        return duplicateId;
    }
}
