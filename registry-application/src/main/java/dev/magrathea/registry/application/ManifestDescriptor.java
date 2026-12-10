package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;

import java.util.Optional;

/**
 * A descriptor parsed from a Manifest document (Registry V2): the Digest it
 * addresses, declared media type and byte size.
 *
 * <p>The declared size is empty when the document omits it, and then no size
 * check applies. A descriptor parsed from an image Manifest addresses a Blob; a
 * descriptor parsed from an index Manifest addresses a child Manifest. Parsing a
 * document shape is an inbound-adapter concern; this value carries the parsed
 * descriptors to the application, which decides visibility. For child Manifest
 * descriptors, the application also compares the declared media type with the
 * persisted representation when one is available.</p>
 */
public record ManifestDescriptor(Digest digest, String mediaType, Optional<Long> declaredSize) {
    public ManifestDescriptor {
        if (digest == null) {
            throw new IllegalArgumentException("digest must not be null");
        }
        if (mediaType == null || mediaType.isBlank()) {
            throw new IllegalArgumentException("mediaType must not be blank");
        }
        declaredSize = declaredSize == null ? Optional.empty() : declaredSize;
    }
}
