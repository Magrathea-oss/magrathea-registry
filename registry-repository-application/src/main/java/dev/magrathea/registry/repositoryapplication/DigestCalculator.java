package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import reactor.core.publisher.Mono;

/**
 * Application port for computing the Registry digest of content (REQ-MVN-001).
 *
 * <p>The Registry computes the Digest from the content and never trusts a
 * client-supplied checksum. The wire computation (SHA-256 via {@code MessageDigest})
 * is delegated to the infrastructure adapter; this port only declares the
 * extraction contract.</p>
 *
 * <p>The interface is named {@code DigestCalculator} rather than {@code Digest}
 * to avoid colliding with the registry-domain {@code Digest} value object.</p>
 */
public interface DigestCalculator {

    /**
     * Computes the Registry digest of the given bytes.
     *
     * @param bytes the content bytes
     * @return a {@code Mono} resolving to the canonical {@link Digest} (0..1)
     */
    Mono<Digest> compute(byte[] bytes);
}
