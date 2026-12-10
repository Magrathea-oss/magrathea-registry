package dev.magrathea.registry.application;

import dev.magrathea.registry.repositoryapplication.StagedUploadNotFoundException;
import dev.magrathea.registry.repositoryapplication.UploadStaging;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Transient application protocol sessions (REQ-OCI-001), not a domain aggregate
 * or a durable store. The opaque ID owns one Repository/image pair. Operations
 * serialize per ID: OPEN -> COMMITTING -> removed on publication, or OPEN with
 * the accepted prefix restored on failure. Sessions are lost on restart.
 *
 * <p>Accepted content lives in {@link UploadStaging} outside request memory, so the
 * accumulated bytes of a session do not grow with the JVM heap, and a staged resource
 * that no longer exists makes its session unknown: {@link #start(String, String)} sweeps
 * the staging of sessions abandoned beyond the idle timeout it is configured with, so an
 * abandoned Upload Session neither holds bytes nor stays resumable forever.</p>
 *
 * <p>No session state lives in the HTTP adapter, and the store decides no protocol
 * status, no Digest match and no capacity limit; those stay with the use case.</p>
 */
public final class RegistryV2UploadSessionStore {

    private final UploadStaging staging;
    private final Duration idleTimeout;
    private final Map<String, State> sessions = new ConcurrentHashMap<>();
    private final Object lifecycleMonitor = new Object();

    public RegistryV2UploadSessionStore(UploadStaging staging, Duration idleTimeout) {
        this.staging = Objects.requireNonNull(staging, "staging");
        this.idleTimeout = Objects.requireNonNull(idleTimeout, "idleTimeout");
    }

    /**
     * Identity equality is intentional: cleanup may only release its own claim, and a
     * claim means one in-flight streamed write owns the session - a chunk append or a
     * commit.
     */
    private static final class State {
        private final String repositoryId;
        private final String imagePath;
        private final long offset;
        private final boolean claimed;

        private State(String repositoryId, String imagePath, long offset, boolean claimed) {
            this.repositoryId = repositoryId;
            this.imagePath = imagePath;
            this.offset = offset;
            this.claimed = claimed;
        }
    }

    /** Immutable protocol input, with no identity or session lifecycle of its own. */
    public sealed interface ChunkRange {
        record Inclusive(long start, long end) implements ChunkRange { }
        enum Unspecified implements ChunkRange { INSTANCE }
        enum Malformed implements ChunkRange { INSTANCE }
    }

    /**
     * Opens a session for one Repository and image path, creating its staged resource
     * and reclaiming the staged bytes of sessions abandoned beyond the idle timeout.
     */
    public Mono<String> start(String repositoryId, String imagePath) {
        return Mono.fromCallable(() -> {
            synchronized (lifecycleMonitor) {
                var claimed = sessions.entrySet().stream()
                    .filter(entry -> entry.getValue().claimed)
                    .map(Map.Entry::getKey)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
                staging.sweep(idleTimeout, claimed).forEach(sessions::remove);
                String id = UUID.randomUUID().toString();
                staging.create(id);
                sessions.put(id, new State(repositoryId, imagePath, 0L, false));
                return id;
            }
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /** The accepted offset, read from the staged content rather than from a copy in memory. */
    public Mono<Long> offset(String repositoryId, String imagePath, String id) {
        return Mono.fromCallable(() -> {
            requireOpen(sessions.get(id), repositoryId, imagePath);
            return stagedSize(id);
        }).subscribeOn(Schedulers.boundedElastic())
            .onErrorResume(StagedUploadNotFoundException.class,
                absent -> Mono.error(new UploadUnknownException()));
    }

    /** Removes the session and its staged content. */
    public Mono<Void> cancel(String repositoryId, String imagePath, String id) {
        return Mono.fromRunnable(() -> sessions.compute(id, (key, state) -> {
            requireOpen(state, repositoryId, imagePath);
            stagedSize(id);
            staging.discard(id);
            return null;
        })).subscribeOn(Schedulers.boundedElastic())
            .onErrorResume(StagedUploadNotFoundException.class,
                absent -> Mono.error(new UploadUnknownException()))
            .then();
    }

    /**
     * Claims a session for one commit, keeping the accepted prefix staged. The final
     * body is streamed into the staged resource by the returned {@link Commit}, because
     * its length is only known once the request body has been read.
     */
    public Mono<Commit> beginCommit(String repositoryId, String imagePath, String id, ChunkRange range) {
        return Mono.fromCallable(() -> {
            synchronized (lifecycleMonitor) {
                return sessions.compute(id, (key, state) -> {
                    requireOpen(state, repositoryId, imagePath);
                    long offset = stagedSize(id);
                    requireOpeningRange(offset, range);
                    return new State(repositoryId, imagePath, offset, true);
                });
            }
        })
            .map(claimed -> new Commit(id, claimed))
            .subscribeOn(Schedulers.boundedElastic())
            .onErrorResume(StagedUploadNotFoundException.class,
                absent -> Mono.error(new UploadUnknownException()));
    }

    /**
     * Claims a session for one streamed chunk append, keeping the accepted prefix
     * staged. The chunk body is streamed into the staged resource by the returned
     * {@link ChunkAppend}, because its length is only known once the request body has
     * been read.
     */
    public Mono<ChunkAppend> beginChunk(String repositoryId, String imagePath, String id,
            ChunkRange range) {
        return Mono.fromCallable(() -> {
            synchronized (lifecycleMonitor) {
                return sessions.compute(id, (key, state) -> {
                    requireOpen(state, repositoryId, imagePath);
                    long offset = stagedSize(id);
                    requireOpeningRange(offset, range);
                    return new State(repositoryId, imagePath, offset, true);
                });
            }
        })
            .map(claimed -> new ChunkAppend(id, claimed))
            .subscribeOn(Schedulers.boundedElastic())
            .onErrorResume(StagedUploadNotFoundException.class,
                absent -> Mono.error(new UploadUnknownException()));
    }

    /**
     * The staging operations of a claimed chunk append. The claim keeps the accepted
     * prefix stable while the chunk body is streamed, the accumulated offset is released
     * once the declared range matches the bytes that arrived, and {@link #close()} rolls
     * that body back to the accepted prefix so the session stays resumable.
     */
    public final class ChunkAppend implements AutoCloseable {

        private final String id;
        private final State claimed;
        private boolean released;

        private ChunkAppend(String id, State claimed) {
            this.id = id;
            this.claimed = claimed;
        }

        /** The accepted offset this chunk starts at. */
        public long offset() {
            return claimed.offset;
        }

        /**
         * Stages the streamed chunk and verifies its declared range against the bytes
         * that arrived, rolling the staged resource back to the accepted prefix when the
         * declaration does not match.
         */
        public Mono<Void> append(Flux<ByteBuffer> chunk, ChunkRange range) {
            return staging.appendStream(id, chunk)
                .subscribeOn(Schedulers.boundedElastic())
                .then(Mono.<Void>fromRunnable(() -> releaseVerified(range)));
        }

        /** The staged byte count behind the accepted prefix. */
        public long stagedSize() {
            return staging.size(id);
        }

        /** Removes the session and its staged content without accepting the chunk. */
        public void abandon() {
            staging.discard(id);
            sessions.remove(id, claimed);
            released = true;
        }

        @Override
        public void close() {
            if (!released) {
                rollbackToAcceptedPrefix();
            }
        }

        private void releaseVerified(ChunkRange range) {
            long after = staging.size(id);
            if (range instanceof ChunkRange.Inclusive) {
                ChunkRange.Inclusive declared = (ChunkRange.Inclusive) range;
                long expectedEnd = claimed.offset + (after - claimed.offset) - 1L;
                if (declared.start() != claimed.offset || declared.end() != expectedEnd) {
                    rollbackToAcceptedPrefix();
                    throw new UploadRangeException(claimed.offset);
                }
            }
            sessions.replace(id, claimed, new State(claimed.repositoryId, claimed.imagePath, after, false));
            released = true;
        }

        private void rollbackToAcceptedPrefix() {
            rollbackClaim(id, claimed);
            released = true;
        }
    }

    /**
     * The staging operations of a claimed commit. The claim keeps the accepted prefix
     * stable while the final body is staged, and {@link #close()} rolls that body back
     * so the session can be committed again.
     */
    public final class Commit implements AutoCloseable {

        private final String id;
        private final State claimed;

        private Commit(String id, State claimed) {
            this.id = id;
            this.claimed = claimed;
        }

        /**
         * Stages the streamed final body and verifies its declared range against the
         * bytes that arrived, rolling the staged resource back to the accepted prefix
         * when the declaration does not match.
         */
        public Mono<Void> appendFinal(Flux<ByteBuffer> finalChunk, ChunkRange range) {
            return staging.appendStream(id, finalChunk)
                .then(Mono.<Void>fromRunnable(() -> verifyFinal(range)))
                .subscribeOn(Schedulers.boundedElastic());
        }

        /** The staged byte count after the final body. */
        public long stagedSize() {
            return staging.size(id);
        }

        /** Streams the committed content in bounded buffers. */
        public Flux<ByteBuffer> content() {
            return staging.content(id);
        }

        /** Releases the claim and the staged content of a published session. */
        public void published() {
            staging.discard(id);
            sessions.remove(id, claimed);
        }

        /** Removes the session and its staged content without publishing anything. */
        public void abandon() {
            staging.discard(id);
            sessions.remove(id, claimed);
        }

        @Override
        public void close() {
            if (!sessions.containsKey(id)) {
                return;
            }
            rollbackClaim(id, claimed);
        }

        private void verifyFinal(ChunkRange range) {
            if (!(range instanceof ChunkRange.Inclusive)) {
                return;
            }
            ChunkRange.Inclusive declared = (ChunkRange.Inclusive) range;
            long after = staging.size(id);
            long expectedEnd = claimed.offset + (after - claimed.offset) - 1L;
            if (declared.start() != claimed.offset || declared.end() != expectedEnd) {
                staging.truncate(id, claimed.offset);
                sessions.replace(id, claimed,
                    new State(claimed.repositoryId, claimed.imagePath, claimed.offset, false));
                throw new UploadRangeException(claimed.offset);
            }
        }
    }

    private long stagedSize(String id) {
        return staging.size(id);
    }

    /**
     * Rolls a claimed staged resource back to the offset its claim accepted and releases
     * the claim, so a rejected streamed write leaves the session resumable. A staged
     * resource that is already gone means the session was reclaimed meanwhile, and the
     * claim is simply dropped.
     */
    private void rollbackClaim(String id, State claimed) {
        if (!sessions.containsKey(id)) {
            return;
        }
        try {
            staging.truncate(id, claimed.offset);
        } catch (StagedUploadNotFoundException absent) {
            sessions.remove(id, claimed);
            return;
        }
        sessions.replace(id, claimed,
            new State(claimed.repositoryId, claimed.imagePath, claimed.offset, false));
    }

    /**
     * A range whose declaration cannot be satisfied by any body is rejected before the
     * final body is staged. The upper bound of an inclusive range is verified once the
     * body has arrived, because a streamed request has no length beforehand.
     */
    private void requireOpeningRange(long offset, ChunkRange range) {
        boolean matches = switch (range) {
            case ChunkRange.Unspecified ignored -> true;
            case ChunkRange.Malformed ignored -> false;
            case ChunkRange.Inclusive(long start, long end) -> start == offset && end >= start;
        };
        if (!matches) {
            throw new UploadRangeException(offset);
        }
    }

    private void requireOpen(State state, String repositoryId, String imagePath) {
        if (state == null || !state.repositoryId.equals(repositoryId)
                || !state.imagePath.equals(imagePath)) {
            throw new UploadUnknownException();
        }
        if (state.claimed) {
            throw new UploadBusyException();
        }
    }

    /** Application protocol failure; does not disclose another image's session. */
    public static final class UploadUnknownException extends RuntimeException {
        public UploadUnknownException() {
            super("Upload Session is unknown for this Repository and image");
        }
    }

    /** Application protocol failure carrying only the owning session's accepted offset. */
    public static final class UploadRangeException extends RuntimeException {
        private final long offset;

        public UploadRangeException(long offset) {
            super("Chunk range does not match the accepted offset and body length");
            this.offset = offset;
        }

        public long offset() {
            return offset;
        }
    }

    /** Typed application concurrency failure while another request owns the session. */
    public static final class UploadBusyException extends RuntimeException {
        public UploadBusyException() {
            super("Upload Session is owned by another request");
        }
    }
}
