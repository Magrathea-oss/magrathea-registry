package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;

/** Result of storing a manifest document (Registry V2): its content digest. */
public record RegistryV2ManifestResult(Digest digest) {
    public RegistryV2ManifestResult {
        if (digest == null) {
            throw new IllegalArgumentException("digest must not be null");
        }
    }
}
