package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;

/** Result of committing a content-addressed blob upload (Registry V2). */
public record RegistryV2UploadResult(Digest digest) {
    public RegistryV2UploadResult {
        if (digest == null) {
            throw new IllegalArgumentException("digest must not be null");
        }
    }
}
