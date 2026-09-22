package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;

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
     * Stores the streamed content as an immutable Blob addressed by the Digest the
     * implementation computes from the streamed bytes, and returns that digest
     * (REQ-CAS-001, REQ-PAC-001).
     *
     * <p>The content is staged on disk chunk by chunk and is never materialized as a
     * byte array, so a publication is bounded by the caller's declared capacity
     * rather than by the memory the request path happens to hold. The Registry
     * computes the Digest from the bytes it receives and never trusts a
     * client-supplied checksum. The staged content is published atomically to its
     * Digest address, so a partial stream never becomes observable at a content
     * address. As in {@code store}, identical content whose Digest already exists is
     * deduplicated and an existing Digest address is never overwritten.</p>
     *
     * <p>The stream is consumed exactly once. A failed or cancelled stream discards
     * its staging entry and never leaves a partial Blob at a Digest address; a stale
     * staging entry surviving termination is removed by the implementation's startup
     * recovery pass.</p>
     *
     * @param content a {@code Flux} of byte buffers carrying the Blob bytes (0..N)
     * @return a {@code Mono} resolving to the stored Blob's digest (0..1)
     */
    Mono<Digest> storeStreamed(Flux<ByteBuffer> content);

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

    /**
     * Streams the stored Blob bytes in the byte range {@code [offset, offset+length)}
     * as a bounded sequence of chunked byte buffers, without materializing the whole
     * Blob in memory (REQ-CAS-001, REQ-PAC-001).
     *
     * <p>The stream is cold: each subscription opens the Blob file, seeks to
     * {@code offset} and reads at most {@code length} bytes in chunks, completing
     * when the range is exhausted. The caller must not hold a subscription open
     * after the response is written; cancelling the subscription closes the Blob
     * file. The chunk count is bounded by the requested length divided by the
     * implementation chunk size, so a bounded range yields a bounded stream.</p>
     *
     * @param digest the content address of the Blob
     * @param offset the first byte of the range (0-based, inclusive)
     * @param length the number of bytes to stream
     * @return a {@code Flux} of chunked byte buffers covering exactly the requested
     *         range (0..N); an absent Blob completes empty, and a range outside the
     *         stored content errors with {@link IllegalArgumentException}
     */
    Flux<ByteBuffer> readStream(Digest digest, long offset, long length);
}
