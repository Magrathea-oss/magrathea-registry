package dev.magrathea.registry.api.adapter;

/**
 * Success JSON body for {@code PUT /repository/{repo}/{path}} (REQ-MVN-001).
 *
 * <p>Carries the Registry-computed digest (with an explicit {@code sha256:}
 * algorithm prefix), the deterministic checksum sidecar content, and the
 * deterministic A-level metadata content — all Registry-generated from the
 * Registry-computed Digest, never trusting a client-supplied checksum.</p>
 */
public record StoreResponse(String digest, String checksumSidecar, String metadata) {

    public StoreResponse {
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
