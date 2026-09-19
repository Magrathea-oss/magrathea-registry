package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;

import java.util.Optional;

/**
 * A descriptor parsed from a Manifest document (Registry V2): the Digest it
 * addresses and its declared byte size.
 *
 * <p>The declared size is empty when the document omits it, and then no size
 * check applies. A descriptor parsed from an image Manifest addresses a Blob; a
 * descriptor parsed from an index Manifest addresses a child Manifest. Parsing a
 * document shape is an inbound-adapter concern; this value carries the parsed
 * descriptors to the application, which decides visibility.</p>
 */
public record ManifestDescriptor(Digest digest, Optional<Long> declaredSize) {
    public ManifestDescriptor {
        if (digest == null) {
            throw new IllegalArgumentException("digest must not be null");
        }
        declaredSize = declaredSize == null ? Optional.empty() : declaredSize;
    }
}
