package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * Application port for a small durable reference store that maps a Native Path
 * to a Blob Digest (REQ-REF-001, REQ-MVN-001).
 *
 * <p>A Reference binds a Native Path to a Blob Digest. References become visible
 * only at atomic Publication; the {@code publish} operation writes all given
 * references together (all-or-nothing) using a create-if-absent primitive, so a
 * rejected publication never leaves partial reference state (no orphan artifact,
 * no orphan sidecar). Re-publishing an identical Digest at an existing Native
 * Path is idempotent (no-op success); a stale/different revision is rejected with
 * {@link ReferenceExistsException}.</p>
 *
 * <p>This is an application boundary; the durable filesystem details are
 * delegated to the infrastructure adapter. No domain rules live here.</p>
 */
public interface ReferenceStore {

    /**
     * Atomically publishes the given references (Native Path to Blob Digest) for
     * a repository, all-or-nothing.
     *
     * <p>Each reference is created if absent; if a target already exists the
     * publication is idempotent when the existing Digest is identical, otherwise
     * it is rejected and none of the references become visible. Concurrent
     * writers of identical content all succeed; concurrent writers of different
     * content cannot both change the same reference.</p>
     *
     * @param repositoryId the repository id (the reference store partition)
     * @param entries      the references to publish, in order
     * @return a {@code Mono} completing when all references are published (0..1);
     *         errors with {@link ReferenceExistsException} on a stale/different
     *         revision
     */
    Mono<Void> publish(String repositoryId, List<ReferenceEntry> entries);

    /**
     * Resolves the Native Path to its Blob Digest for a repository.
     *
     * @param repositoryId the repository id
     * @param path         the Native Path to resolve
     * @return a {@code Mono} resolving to the Digest, or completing empty (0..1)
     *         when no Reference exists at the Native Path
     */
    Mono<Digest> resolve(String repositoryId, NativePath path);
}
