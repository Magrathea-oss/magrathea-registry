package dev.magrathea.registry.repositoryapplication;

/**
 * Profile-carried protocol behavior for a bundled abstract profile
 * (REQ-PRO-001, REQ-MVN-001).
 *
 * <p>Protocol behavior is carried by YAML profiles, never hard-coded in
 * application code. The abstract profile (e.g. {@code maven-hosted}) declares the
 * wire suffixes that identify Registry-owned documents: the checksum sidecar
 * suffix and the artifact-level metadata suffix. A concrete repository inherits
 * and selects this bundled behavior; it cannot add or replace protocol rules.</p>
 */
public record ProtocolBehavior(String checksumSidecarSuffix, String metadataSuffix) {

    public ProtocolBehavior {
        if (checksumSidecarSuffix == null || checksumSidecarSuffix.isBlank()) {
            throw new IllegalArgumentException("checksum sidecar suffix must not be blank");
        }
        if (metadataSuffix == null || metadataSuffix.isBlank()) {
            throw new IllegalArgumentException("metadata suffix must not be blank");
        }
    }
}
