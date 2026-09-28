package dev.magrathea.registry.repositoryapplication;

import java.util.Objects;

/**
 * Immutable output document from a Pacman signing authority.
 *
 * <p>It contains public key identity, a stable key generation used by publication
 * idempotency, and detached-signature bytes. It contains no private key material.</p>
 */
public record PacmanDetachedSignature(String keyId, String keyGeneration, byte[] content) {

    public PacmanDetachedSignature {
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException("keyId must not be blank");
        }
        if (keyGeneration == null || keyGeneration.isBlank()) {
            throw new IllegalArgumentException("keyGeneration must not be blank");
        }
        Objects.requireNonNull(content, "content");
        content = content.clone();
    }

    @Override
    public byte[] content() {
        return content.clone();
    }
}
