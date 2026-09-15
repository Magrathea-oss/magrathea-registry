package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import reactor.core.publisher.Mono;

/**
 * Application port for an immutable, content-addressed blob store (REQ-CAS-001).
 *
 * <p>A Blob is immutable and addressed by its Registry-computed Digest. The
 * {@code store} operation computes the content address from the caller-supplied
 * {@code Digest} (derived by the {@link DigestCalculator} port) and writes the
 * content once; identical content whose Digest already exists is deduplicated
 * and returns the existing Blob. A Blob is never overwritten.</p>
 *
 * <p>This is an application boundary; the filesystem and wire details are
 * delegated to the infrastructure adapter. No domain rules live here.</p>
 */
public interface BlobStore {

    /**
     * Stores the given bytes as an immutable Blob addressed by {@code digest}
     * and returns the digest of the stored Blob.
     *
     * <p>Content-addressed and deduplicating: storing content whose Digest
     * already exists returns the existing Blob without rewriting it. A Blob at
     * an existing Digest address is never overwritten.</p>
     *
     * @param digest the Registry-computed digest of {@code bytes} (the content address)
     * @param bytes  the content bytes to store immutably
     * @return a {@code Mono} resolving to the stored Blob's digest (0..1)
     */
    Mono<Digest> store(Digest digest, byte[] bytes);

    /**
     * Reads the immutable Blob addressed by {@code digest}.
     *
     * @param digest the content address of the Blob
     * @return a {@code Mono} resolving to the stored bytes, or completing empty
     *         (0..1) when no Blob exists at the Digest address
     */
    Mono<byte[]> read(Digest digest);

    /** Returns the stored content length without materializing the Blob, or empty if absent (0..1). */
    Mono<Long> size(Digest digest);
}
