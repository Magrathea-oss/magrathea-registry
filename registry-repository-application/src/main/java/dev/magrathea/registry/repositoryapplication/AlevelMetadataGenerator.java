package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import reactor.core.publisher.Mono;

/**
 * Application port for generating deterministic artifact-level (A-level) metadata
 * wire content (REQ-MVN-001).
 *
 * <p>The metadata is generated deterministically from the artifact's Native Path
 * and the Registry-computed Digest, and served alongside the artifact at its
 * Native Path. The wire construction (JSON via a maintained library) is delegated
 * to the infrastructure adapter behind this port; application code performs no
 * hand-written structured-string concatenation.</p>
 */
public interface AlevelMetadataGenerator {

    /**
     * Generates the deterministic A-level metadata bytes for the artifact.
     *
     * @param digest the Registry-computed Digest of the artifact
     * @param path   the artifact Native Path
     * @return a {@code Mono} resolving to the metadata bytes (0..1)
     */
    Mono<byte[]> generate(Digest digest, NativePath path);
}
