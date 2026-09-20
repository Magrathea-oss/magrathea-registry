package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;

/**
 * Outcome of reading a hosted artifact by Native Path with its Registry-computed
 * identity (REQ-HF-001).
 *
 * <p>Carries the Registry-computed Digest of the stored Blob, the stored content
 * length, and the stored bytes. The Digest is the content address the Registry
 * computed at store time, never a client-supplied checksum, so a serving route can
 * report it as the artifact identity without recomputing it.</p>
 */
public record HostedArtifactReadResult(Digest digest, long size, byte[] bytes) {

    public HostedArtifactReadResult {
        if (digest == null) {
            throw new IllegalArgumentException("digest must not be null");
        }
        if (size < 0) {
            throw new IllegalArgumentException("size must not be negative");
        }
        if (bytes == null) {
            throw new IllegalArgumentException("bytes must not be null");
        }
    }
}
