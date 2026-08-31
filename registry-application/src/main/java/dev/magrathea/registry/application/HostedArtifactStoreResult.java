package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;

/**
 * Outcome of storing a hosted artifact by Native Path (REQ-MVN-001).
 *
 * <p>Carries the Registry-computed Digest of the artifact, the deterministic
 * checksum sidecar content, and the deterministic A-level metadata content. The
 * sidecar and metadata are Registry-generated from the Registry-computed Digest
 * and never trust a client-supplied checksum.</p>
 */
public record HostedArtifactStoreResult(Digest digest, String checksumSidecar, String metadata) {

    public HostedArtifactStoreResult {
        if (digest == null) {
            throw new IllegalArgumentException("digest must not be null");
        }
        if (checksumSidecar == null) {
            throw new IllegalArgumentException("checksumSidecar must not be null");
        }
        if (metadata == null) {
            throw new IllegalArgumentException("metadata must not be null");
        }
    }
}
