package dev.magrathea.registry.application;

/**
 * Raised when a mounted Repository has no compiled capability for a requested
 * protocol route. The inbound protocol adapter may intentionally map this to the
 * same response as an unknown Repository so unsupported capabilities are not
 * disclosed.
 */
public final class UnsupportedRepositoryProtocolException extends RuntimeException {

    public UnsupportedRepositoryProtocolException(String repositoryId, String capability) {
        super("repository '" + repositoryId + "' does not declare protocol capability '" + capability + "'");
    }
}
