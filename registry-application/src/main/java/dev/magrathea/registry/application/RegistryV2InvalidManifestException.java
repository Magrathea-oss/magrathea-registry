package dev.magrathea.registry.application;

/**
 * Typed rejection of a Manifest that cannot be published (Registry V2).
 *
 * <p>The Registry accepts a Manifest only when the Blobs it references are
 * already published for the same Repository and image path, so a Manifest never
 * dangles. A missing referenced Blob is a client error, surfaced as a typed
 * application exception and mapped to a {@code 400} by the adapter.</p>
 */
public final class RegistryV2InvalidManifestException extends RuntimeException {

    public RegistryV2InvalidManifestException(String message) {
        super(message);
    }
}
