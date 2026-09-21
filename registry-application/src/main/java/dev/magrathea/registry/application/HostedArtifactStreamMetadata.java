package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;

/**
 * Stored identity of a hosted artifact by Native Path, without its content
 * (REQ-PAC-001, REQ-HF-001).
 *
 * <p>Carries the Registry-computed Digest of the stored Blob and the stored
 * content length. A serving route uses it to report the content length and the
 * content range total before streaming the bytes, so the content is never
 * materialized in memory to answer a size or range question.</p>
 */
public record HostedArtifactStreamMetadata(Digest digest, long size) {

    public HostedArtifactStreamMetadata {
        if (digest == null) {
            throw new IllegalArgumentException("digest must not be null");
        }
        if (size < 0) {
            throw new IllegalArgumentException("size must not be negative");
        }
    }
}
