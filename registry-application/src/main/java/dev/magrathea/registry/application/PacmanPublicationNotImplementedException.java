package dev.magrathea.registry.application;

/**
 * Honest boundary outcome while server-managed release generation is not yet delivered.
 *
 * <p>This prevents a configured signer from turning the current fail-closed signing
 * slice into a false publication success before generated metadata, immutable release
 * sets and the current-pointer switch exist. Package identity inspection already precedes
 * this boundary.</p>
 */
public final class PacmanPublicationNotImplementedException extends RuntimeException {

    public PacmanPublicationNotImplementedException(String message) {
        super(message);
    }
}
