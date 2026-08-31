package dev.magrathea.registry.application;

/**
 * Classification of a Native Path for routing in the inbound HTTP adapter
 * (REQ-MVN-001).
 *
 * <p>An artifact Native Path may resolve to the stored artifact, a Registry-owned
 * checksum sidecar, or a Registry-owned A-level metadata document, depending on
 * the profile-carried protocol suffixes. An absent repository is reported so the
 * adapter can reject the request (404/409).</p>
 */
public enum PathKind {
    ARTIFACT,
    CHECKSUM_SIDECAR,
    METADATA,
    ABSENT_REPOSITORY
}
