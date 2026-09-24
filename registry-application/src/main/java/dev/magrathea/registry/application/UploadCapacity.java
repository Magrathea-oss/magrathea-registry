package dev.magrathea.registry.application;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounds a streamed request body by the declared upload capacity (REQ-PAC-001,
 * REQ-OCI-001).
 *
 * <p>The hosted write paths accept a content stream whose length is not known before
 * the body arrives: a hosted publication PUT, the final body of a Registry V2 Upload
 * Session commit and the chunk body of a Registry V2 Upload Session PATCH. None of them
 * may accumulate bytes in memory, and none may let content beyond the declared capacity
 * reach the staging store. This helper wraps the stream so the emission that crosses the
 * budget errors and cancels the upstream read, which keeps the staged bytes inside the
 * capacity without pre-reading the body.</p>
 *
 * <p>Package-private and stateless apart from the per-subscription counter: the budget
 * and the reported capacity are inputs, and no repository rule lives here.</p>
 */
final class UploadCapacity {

    private UploadCapacity() {
    }

    /**
     * Wraps {@code content} so the emission that crosses {@code budget} errors and
     * cancels the upstream stream. The received count is per subscription, never shared
     * across them.
     *
     * @param content   the request body stream
     * @param budget    the bytes still allowed for this stream
     * @param capacity  the declared upload capacity reported on a rejection
     * @return a cold {@code Flux} of byte buffers bounded by {@code budget}
     */
    static Flux<ByteBuffer> limit(Flux<ByteBuffer> content, long budget, long capacity) {
        return limit(content, budget, capacity, 0L);
    }

    /**
     * Wraps {@code content} so the emission that crosses {@code budget} errors and
     * cancels the upstream stream, counting from {@code alreadyStaged} so a rejection
     * reports the staged total rather than the bytes of one request.
     *
     * @param content      the request body stream
     * @param budget       the absolute byte count the staged content may not pass
     * @param capacity     the declared upload capacity reported on a rejection
     * @param alreadyStaged the bytes already staged before this stream arrives
     * @return a cold {@code Flux} of byte buffers bounded by {@code budget}
     */
    static Flux<ByteBuffer> limit(Flux<ByteBuffer> content, long budget, long capacity, long alreadyStaged) {
        return Flux.defer(() -> {
            AtomicLong received = new AtomicLong(alreadyStaged);
            return content.concatMap(chunk -> {
                long total = received.addAndGet(chunk.remaining());
                if (total > budget) {
                    return Mono.error(new ArtifactTooLargeException(total, capacity));
                }
                return Mono.just(chunk);
            });
        });
    }
}
