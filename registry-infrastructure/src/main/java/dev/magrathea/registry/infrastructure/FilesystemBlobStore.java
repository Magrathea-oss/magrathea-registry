package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.core.publisher.SynchronousSink;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Infrastructure adapter implementing the {@link BlobStore} port as an immutable,
 * content-addressed blob store on the filesystem (REQ-CAS-001, REQ-MVN-001).
 *
 * <p>Blobs are addressed by their Registry-computed Digest under a configurable
 * data directory (e.g. {@code registry-data}/blobs). Writes are content-addressed
 * and create-if-absent: identical content whose Digest already exists is
 * deduplicated (the existing Blob is returned), and an existing Digest address is
 * never overwritten. Each write is termination-safe: bytes are first written to
 * a temporary file in the same directory, then atomically moved to the Digest
 * address, so a partially written Blob is never observable at its content
 * address. The blocking filesystem calls are isolated on a dedicated
 * scheduler.</p>
 */
public final class FilesystemBlobStore implements BlobStore {

    /** Streaming read chunk size: bounded per-emission, never the whole Blob. */
    static final int STREAM_CHUNK_SIZE = 64 * 1024;

    private final Path blobsDir;

    public FilesystemBlobStore(Path dataDir) {
        this.blobsDir = Objects.requireNonNull(dataDir, "dataDir").resolve("blobs");
        recoverBlocking();
    }

    @Override
    public Mono<Digest> store(Digest digest, byte[] bytes) {
        return Mono.fromCallable(() -> {
            writeBlocking(digest, bytes);
            return digest;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private void writeBlocking(Digest digest, byte[] bytes) throws IOException {
        Path target = resolveBlob(digest);
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "blob-", ".tmp");
        try {
            Files.write(temp, bytes);
            if (Files.exists(target)) {
                // Content-addressed dedup: identical content whose Digest already
                // exists returns the existing Blob; an existing Digest address is
                // never overwritten.
                Files.deleteIfExists(temp);
                return;
            }
            // Termination-safe publish: atomically move the fully written temp
            // file to the Digest address. Without REPLACE_EXISTING a concurrent
            // identical writer that wins the address first causes this move to
            // fail with FileAlreadyExistsException, which is dedup, not a
            // corruption.
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.FileAlreadyExistsException concurrent) {
                Files.deleteIfExists(temp);
            }
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(temp);
            throw failure;
        }
    }

    /**
     * A staging entry: the temp file that carries the streamed bytes, the digest
     * provider updated by every written byte, and the scratch buffer that bounds the
     * copy memory per emission regardless of the upstream chunk size.
     */
    private static final class Stage {
        private final Path temp;
        private final OutputStream out;
        private final MessageDigest digest;
        private final byte[] scratch = new byte[STREAM_CHUNK_SIZE];

        Stage(Path temp, OutputStream out, MessageDigest digest) {
            this.temp = temp;
            this.out = out;
            this.digest = digest;
        }
    }

    @Override
    public Mono<Digest> storeStreamed(Flux<ByteBuffer> content) {
        return Mono.fromCallable(this::openStage)
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(stage -> content
                .concatMap(chunk -> Mono.<Void>fromRunnable(() -> writeChunk(stage, chunk))
                    .subscribeOn(Schedulers.boundedElastic()))
                .then(Mono.fromCallable(() -> commitStage(stage))
                    .subscribeOn(Schedulers.boundedElastic()))
                .doOnCancel(() -> discardStage(stage))
                .onErrorResume(failure -> {
                    discardStage(stage);
                    return Mono.error(failure);
                }));
    }

    private Stage openStage() throws IOException {
        Files.createDirectories(blobsDir);
        Path temp = Files.createTempFile(blobsDir, "blob-", ".tmp");
        return new Stage(temp,
            Files.newOutputStream(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING),
            Sha256Digest.newDigest());
    }

    private void writeChunk(Stage stage, ByteBuffer chunk) {
        try {
            while (chunk.hasRemaining()) {
                int read = Math.min(stage.scratch.length, chunk.remaining());
                chunk.get(stage.scratch, 0, read);
                stage.out.write(stage.scratch, 0, read);
                stage.digest.update(stage.scratch, 0, read);
            }
        } catch (IOException failure) {
            // The write runs inside a fromRunnable handoff, which cannot carry a
            // checked exception; the unchecked wrapper aborts the stream and the
            // staging entry is discarded.
            throw new java.io.UncheckedIOException("unable to stage the streamed content", failure);
        }
    }

    private Digest commitStage(Stage stage) throws IOException {
        stage.out.close();
        Digest digest = Sha256Digest.digestOf(stage.digest.digest());
        Path target = resolveBlob(digest);
        if (Files.exists(target)) {
            // Content-addressed dedup, the same rule as the buffered write: an
            // existing Digest address is never overwritten.
            Files.deleteIfExists(stage.temp);
            return digest;
        }
        try {
            Files.move(stage.temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.FileAlreadyExistsException concurrent) {
            Files.deleteIfExists(stage.temp);
        }
        return digest;
    }

    private void discardStage(Stage stage) {
        try {
            stage.out.close();
        } catch (IOException ignored) {
            // The staging entry is being discarded; a failed close changes nothing.
        }
        try {
            Files.deleteIfExists(stage.temp);
        } catch (IOException ignored) {
            // The staging entry is being discarded; the startup recovery pass removes
            // any stale temp file that survives termination.
        }
    }

    @Override
    public Mono<byte[]> read(Digest digest) {
        return Mono.fromCallable(() -> readBlocking(digest))
            .subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<Long> size(Digest digest) {
        return Mono.fromCallable(() -> {
            Path target = resolveBlob(digest);
            return Files.isRegularFile(target) ? Files.size(target) : null;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Flux<ByteBuffer> readStream(Digest digest, long offset, long length) {
        return Flux.<ByteBuffer, StreamState>generate(
                () -> openStreamBlocking(digest, offset, length),
                (StreamState state, SynchronousSink<ByteBuffer> sink) -> {
                    if (state == null || state.remaining() <= 0L) {
                        sink.complete();
                        return state;
                    }
                    ByteBuffer buffer = ByteBuffer.allocate(
                        (int) Math.min(STREAM_CHUNK_SIZE, state.remaining()));
                    int read;
                    try {
                        read = state.channel().read(buffer);
                    } catch (IOException failure) {
                        sink.error(failure);
                        return state;
                    }
                    if (read <= 0) {
                        sink.complete();
                        return state;
                    }
                    buffer.flip();
                    sink.next(buffer);
                    return new StreamState(state.channel(), state.remaining() - read);
                },
                state -> closeStreamBlocking(state))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private record StreamState(FileChannel channel, long remaining) { }

    private StreamState openStreamBlocking(Digest digest, long offset, long length) throws IOException {
        Path target = resolveBlob(digest);
        if (!Files.isRegularFile(target)) {
            return null;
        }
        long stored = Files.size(target);
        if (offset < 0L || length < 0L || offset + length > stored) {
            throw new IllegalArgumentException(
                "byte range [" + offset + ", " + (offset + length) + ") is outside the stored content of " + stored);
        }
        if (length == 0L) {
            return null;
        }
        FileChannel channel = FileChannel.open(target, StandardOpenOption.READ);
        channel.position(offset);
        return new StreamState(channel, length);
    }

    private void closeStreamBlocking(StreamState state) {
        if (state == null || state.channel() == null) {
            return;
        }
        try {
            state.channel().close();
        } catch (IOException ignored) {
            // Closing on teardown is best-effort; the Blob file is immutable.
        }
    }

    private byte[] readBlocking(Digest digest) throws IOException {
        Path target = resolveBlob(digest);
        if (!Files.exists(target)) {
            return null;
        }
        return Files.readAllBytes(target);
    }

    private Path resolveBlob(Digest digest) {
        // The Digest hex is a fixed 64-lowercase-hex content address; it never
        // contains path separators or dot segments, so containment is structural.
        return resolveSafely(blobsDir, digest.hex());
    }

    /**
     * Recovery pass (startup): removes any stale partial temp file left by a
     * terminated write. A temp file is never served by its Digest address, so
     * this is hygiene only; it must not remove a committed Blob.
     */
    private void recoverBlocking() {
        if (!Files.isDirectory(blobsDir)) {
            return;
        }
        try (Stream<Path> files = Files.list(blobsDir)) {
            List<Path> temps = files.filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().startsWith("blob-"))
                .toList();
            for (Path temp : temps) {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            // Recovery is best-effort; a failure must not take the store down.
        }
    }

    /**
     * Resolves segments under {@code root} after normalizing "." and ".." and
     * rejects any segment that would escape the data directory.
     */
    private Path resolveSafely(Path root, String... segments) {
        Path base = root.toAbsolutePath().normalize();
        Path resolved = base;
        for (String segment : segments) {
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("path segment '" + segment + "' is not allowed");
            }
            resolved = resolved.resolve(segment);
        }
        resolved = resolved.normalize();
        if (!resolved.startsWith(base)) {
            throw new IllegalArgumentException("path escapes the data directory");
        }
        return resolved;
    }
}
