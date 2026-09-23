package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.repositoryapplication.StagedUploadNotFoundException;
import dev.magrathea.registry.repositoryapplication.UploadStaging;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.stream.Stream;

/**
 * Filesystem adapter for {@link UploadStaging} (REQ-OCI-001).
 *
 * <p>Each Upload Session owns one staged file under {@code uploads/} beside the stored
 * Blobs, named after the opaque session id. Accepted chunks are appended, the committed
 * content is streamed back in bounded buffers through the same mechanics the Blob store
 * uses, and a rejected final chunk is rolled back by truncating the staged file to the
 * accepted prefix, so no request body is materialized as a byte array and no accepted
 * content accumulates in JVM memory.</p>
 *
 * <p>Staged content is transient by contract: the constructor removes whatever the
 * previous process left in {@code uploads/}, because an Upload Session that survived no
 * restart can hold nothing an application may later publish, and {@link #sweep(Duration)}
 * reclaims the staged bytes of sessions that were abandoned while the process was
 * alive. The staging directory holds no published content, so removing it entirely at
 * startup cannot remove a Blob.</p>
 *
 * <p>Thin adapter following {@code extract -> delegate -> response}: it decides nothing
 * about which session exists, which repository owns it, whether a Digest matches or
 * whether a range is valid. The blocking file calls stay on an elastic scheduler, and no
 * production method blocks or subscribes.</p>
 */
public final class FilesystemUploadStaging implements UploadStaging {

    private final Path stagingDir;

    public FilesystemUploadStaging(Path dataDir) {
        this.stagingDir = dataDir.toAbsolutePath().normalize().resolve("uploads");
        recoverBlocking();
    }

    @Override
    public void create(String sessionId) {
        try {
            Files.createDirectories(stagingDir);
            Files.deleteIfExists(staged(sessionId));
            Files.createFile(staged(sessionId));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public void append(String sessionId, byte[] chunk) {
        if (chunk == null || chunk.length == 0) {
            requireStaged(sessionId);
            return;
        }
        try {
            Files.write(staged(sessionId), chunk, StandardOpenOption.WRITE, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        } catch (java.nio.file.NoSuchFileException absent) {
            throw new StagedUploadNotFoundException(sessionId);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public Mono<Void> appendStream(String sessionId, Flux<ByteBuffer> body) {
        return Mono.fromCallable(() -> openAppendBlocking(sessionId))
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(output -> writeAll(output, body))
            .then();
    }

    @Override
    public long size(String sessionId) {
        try {
            return Files.size(staged(sessionId));
        } catch (java.nio.file.NoSuchFileException absent) {
            throw new StagedUploadNotFoundException(sessionId);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public void truncate(String sessionId, long length) {
        requireStaged(sessionId);
        try (FileChannel channel = FileChannel.open(staged(sessionId), StandardOpenOption.WRITE)) {
            channel.truncate(length);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public void discard(String sessionId) {
        try {
            Files.deleteIfExists(staged(sessionId));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public Flux<ByteBuffer> content(String sessionId) {
        return ChunkedFileStreams.stream(staged(sessionId));
    }

    @Override
    public void sweep(Duration idle) {
        if (!Files.isDirectory(stagingDir)) {
            return;
        }
        long cutoff = System.currentTimeMillis() - idle.toMillis();
        try (Stream<Path> entries = Files.list(stagingDir)) {
            for (Path entry : entries.toList()) {
                if (!Files.isRegularFile(entry)) {
                    continue;
                }
                FileTime touched = Files.getLastModifiedTime(entry);
                if (touched.toMillis() <= cutoff) {
                    Files.deleteIfExists(entry);
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private OutputStream openAppendBlocking(String sessionId) throws IOException {
        requireStaged(sessionId);
        return Files.newOutputStream(staged(sessionId), StandardOpenOption.WRITE, StandardOpenOption.APPEND);
    }

    private Mono<Void> writeAll(OutputStream output, Flux<ByteBuffer> body) {
        return Flux.from(body)
            .concatMap(chunk -> Mono.<Void>fromRunnable(() -> writeChunk(output, chunk))
                .subscribeOn(Schedulers.boundedElastic()))
            .doOnCancel(() -> closeQuietly(output))
            .then(Mono.fromRunnable(() -> closeQuietly(output)));
    }

    private void writeChunk(OutputStream output, ByteBuffer chunk) {
        byte[] bytes = new byte[chunk.remaining()];
        chunk.get(bytes);
        try {
            output.write(bytes);
        } catch (IOException failure) {
            closeQuietly(output);
            throw new UncheckedIOException(failure);
        }
    }

    private void closeQuietly(OutputStream output) {
        try {
            output.close();
        } catch (IOException ignored) {
            // Closing on teardown is best-effort; the staged file stays on disk for the session.
        }
    }

    private void requireStaged(String sessionId) {
        if (!Files.isRegularFile(staged(sessionId))) {
            throw new StagedUploadNotFoundException(sessionId);
        }
    }

    private Path staged(String sessionId) {
        if (!sessionId.matches("[0-9a-fA-F-]{36}")) {
            throw new IllegalArgumentException("session id '" + sessionId + "' cannot address a staged resource");
        }
        return stagingDir.resolve(sessionId + ".staged");
    }

    private void recoverBlocking() {
        if (!Files.isDirectory(stagingDir)) {
            return;
        }
        try (Stream<Path> entries = Files.list(stagingDir)) {
            for (Path entry : entries.toList()) {
                Files.deleteIfExists(entry);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
