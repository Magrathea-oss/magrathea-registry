package dev.magrathea.registry.application;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Transient application protocol sessions (REQ-OCI-001), not a domain aggregate
 * or a durable store. The opaque ID owns one Repository/image pair. Operations
 * serialize per ID: OPEN -> COMMITTING -> removed on publication, or OPEN with
 * the accepted PATCH prefix restored on failure. Sessions are lost on restart.
 *
 * <p>Byte-array staging is retained here; this is not streaming or a claim of
 * capacity/expiry qualification. No session state lives in the HTTP adapter.</p>
 */
public final class RegistryV2UploadSessionStore {
    /** Request-scoped projection of accepted bytes; callers must not mutate the body. */
    public record Session(String repositoryId, String imagePath, byte[] bytes) { }

    // Identity equality is intentional: cleanup may only release its own commit claim.
    private static final class State {
        private final Session accepted;
        private final byte[] committing;

        private State(Session accepted, byte[] committing) {
            this.accepted = accepted;
            this.committing = committing;
        }
    }

    private final Map<String, State> sessions = new ConcurrentHashMap<>();

    public String start(String repositoryId, String imagePath) {
        String id = UUID.randomUUID().toString();
        sessions.put(id, new State(new Session(repositoryId, imagePath, new byte[0]), null));
        return id;
    }

    /** Immutable protocol input, with no identity or session lifecycle of its own. */
    public sealed interface ChunkRange {
        record Inclusive(long start, long end) implements ChunkRange { }
        enum Unspecified implements ChunkRange { INSTANCE }
        enum Malformed implements ChunkRange { INSTANCE }
    }

    public int append(String repositoryId, String imagePath, String id, byte[] chunk, ChunkRange range) {
        State updated = sessions.compute(id, (key, state) -> {
            requireOpen(state, repositoryId, imagePath);
            requireRange(state, chunk, range);
            return new State(new Session(repositoryId, imagePath,
                concatenate(state.accepted.bytes(), chunk)), null);
        });
        return updated.accepted.bytes().length;
    }

    public int offset(String repositoryId, String imagePath, String id) {
        State state = sessions.get(id);
        requireOpen(state, repositoryId, imagePath);
        return state.accepted.bytes().length;
    }

    public void cancel(String repositoryId, String imagePath, String id) {
        sessions.compute(id, (key, state) -> {
            requireOpen(state, repositoryId, imagePath);
            return null;
        });
    }

    /** Claims a stable prefix and candidate body without accepting the final chunk yet. */
    public Commit beginCommit(String repositoryId, String imagePath, String id,
            byte[] finalChunk, ChunkRange range) {
        State claimed = sessions.compute(id, (key, state) -> {
            requireOpen(state, repositoryId, imagePath);
            requireRange(state, finalChunk, range);
            return new State(state.accepted, concatenate(state.accepted.bytes(), finalChunk));
        });
        return new Commit(id, claimed);
    }

    /** Application resource with identity semantics; close rolls back only this claim. */
    public final class Commit implements AutoCloseable {
        private final String id;
        private final State claimed;

        private Commit(String id, State claimed) {
            this.id = id;
            this.claimed = claimed;
        }

        public byte[] bytes() {
            return claimed.committing;
        }

        public void published() {
            sessions.remove(id, claimed);
        }

        @Override
        public void close() {
            sessions.replace(id, claimed, new State(claimed.accepted, null));
        }
    }

    private void requireRange(State state, byte[] chunk, ChunkRange range) {
        int offset = state.accepted.bytes().length;
        int length = chunk == null ? 0 : chunk.length;
        boolean matches = switch (range) {
            case ChunkRange.Unspecified ignored -> true;
            case ChunkRange.Malformed ignored -> false;
            case ChunkRange.Inclusive(long start, long end) -> start == offset && end >= start
                && end == (long) offset + length - 1;
        };
        if (!matches) {
            throw new UploadRangeException(offset);
        }
    }

    private byte[] concatenate(byte[] prefix, byte[] suffix) {
        if (suffix == null || suffix.length == 0) {
            return prefix;
        }
        byte[] combined = Arrays.copyOf(prefix, Math.addExact(prefix.length, suffix.length));
        System.arraycopy(suffix, 0, combined, prefix.length, suffix.length);
        return combined;
    }

    private void requireOpen(State state, String repositoryId, String imagePath) {
        if (state == null || !state.accepted.repositoryId().equals(repositoryId)
                || !state.accepted.imagePath().equals(imagePath)) {
            throw new UploadUnknownException();
        }
        if (state.committing != null) {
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
        private final int offset;

        public UploadRangeException(int offset) {
            super("Chunk range does not match the accepted offset and body length");
            this.offset = offset;
        }

        public int offset() {
            return offset;
        }
    }

    /** Typed application concurrency failure while publication owns the session. */
    public static final class UploadBusyException extends RuntimeException {
        public UploadBusyException() {
            super("Upload Session is committing");
        }
    }
}
