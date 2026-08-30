package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;

/**
 * Outcome of storing a Maven release artifact by Native Path (REQ-MVN-001).
 *
 * <p>Carries the Registry-computed Digest of the artifact and the deterministic
 * checksum sidecar content derived from that Registry-computed Digest. The
 * sidecar never trusts a client-supplied checksum.</p>
 */
public record MavenArtifactStoreResult(Digest digest, String sha256Sidecar) {

    public MavenArtifactStoreResult {
        if (digest == null) {
            throw new IllegalArgumentException("digest must not be null");
        }
        if (sha256Sidecar == null) {
            throw new IllegalArgumentException("sha256Sidecar must not be null");
        }
    }
}
