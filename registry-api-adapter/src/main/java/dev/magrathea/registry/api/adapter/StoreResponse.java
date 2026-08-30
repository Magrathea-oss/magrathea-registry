package dev.magrathea.registry.api.adapter;

/**
 * Success JSON body for {@code PUT /repository/{repo}/{path}} (REQ-MVN-001).
 *
 * <p>Carries the Registry-computed digest (with an explicit {@code sha256:}
 * algorithm prefix) and the deterministic checksum sidecar content derived from
 * that Registry-computed Digest. The sidecar never trusts a client-supplied
 * checksum.</p>
 */
public record StoreResponse(String digest, String sha256Sidecar) {

    public StoreResponse {
        if (digest == null) {
            throw new IllegalArgumentException("digest must not be null");
        }
        if (sha256Sidecar == null) {
            throw new IllegalArgumentException("sha256Sidecar must not be null");
        }
    }
}
