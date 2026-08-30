package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.RepositoryRef;
import reactor.core.publisher.Mono;

/**
 * Application port for an immutable document store addressed by Native Path
 * (REQ-MVN-001).
 *
 * <p>A release artifact is stored as an immutable Blob at its Native Path in a
 * hosted Repository; reading returns the Blob at that Native Path. The
 * {@code RepositoryRef} identifies the repository and the {@code NativePath}
 * identifies the artifact within it. The {@code Mono<Digest>} returned by
 * {@code store} is the Registry-computed digest of the stored Blob.</p>
 *
 * <p>This is an application boundary; the wire/format and filesystem details are
 * delegated to the infrastructure adapter. No domain rules live here.</p>
 */
public interface BlobStore {

    /**
     * Stores the given bytes as an immutable Blob at {@code path} in the
     * repository and returns the Registry-computed digest of the stored Blob.
     *
     * @param repository the hosted repository (identity and registry digest)
     * @param path       the artifact Native Path within the repository
     * @param bytes      the artifact bytes to store immutably
     * @return a {@code Mono} resolving to the stored Blob's digest (0..1); errors
     *         with {@link ImmutableBlobException} when the target already exists
     */
    Mono<Digest> store(RepositoryRef repository, NativePath path, byte[] bytes);

    /**
     * Reads the immutable Blob addressed by {@code path} in the repository.
     *
     * @param repository the hosted repository
     * @param path       the artifact Native Path within the repository
     * @return a {@code Mono} resolving to the stored bytes, or completing empty
     *         (0..1) when no Blob exists at the Native Path
     */
    Mono<byte[]> read(RepositoryRef repository, NativePath path);
}
