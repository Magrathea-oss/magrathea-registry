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
import java.nio.channels.Channels;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Filesystem adapter for {@link UploadStaging} (REQ-OCI-001, REQ-PAC-001).
 *
 * <p>Each transient upload owns one staged file under {@code uploads/} beside the stored
 * Blobs, named after its opaque id. OCI Upload Session chunks are appended and may roll
 * back to an accepted prefix; a Pacman package-only request is replayed to its inspection
 * and signing collaborators and then discarded on the fail-closed outcome. Content is streamed back
 * in bounded buffers through the same mechanics the Blob store uses, so no request body
 * is materialized as a byte array and no accepted content accumulates in JVM memory.</p>
 *
 * <p>Staged content is transient by contract: startup removes whatever a prior process
 * left in {@code uploads/} only while holding the exclusive per-store OS lock, so a new
 * Registry instance cannot remove staging owned by a live peer. The
 * {@link #sweep(Duration, Set)} operation reclaims idle staged bytes but skips files locked by
 * an in-flight append or read,
 * including operations in another process. The staging directory holds no published content,
 * so cleanup cannot remove a Blob.</p>
 *
 * <p>Thin adapter following {@code extract -> delegate -> response}: it decides nothing
 * about which session exists, which repository owns it, whether a Digest matches or
 * whether a range is valid. The blocking file calls stay on an elastic scheduler, and no
 * production method blocks or subscribes.</p>
 */
public final class FilesystemUploadStaging implements UploadStaging, AutoCloseable {

    private final Path stagingDir;
    private final FilesystemStartupGuard.Lease startupLease;

    public FilesystemUploadStaging(Path dataDir) {
        Path root = dataDir.toAbsolutePath().normalize();
        this.stagingDir = root.resolve("uploads");
        try {
            this.startupLease = FilesystemStartupGuard.recover(root, "uploads", this::recoverBlocking);
        } catch (IOException failure) {
            throw new UncheckedIOException("unable to recover filesystem Upload staging", failure);
        }
    }

    @Override
    public void close() throws IOException {
        startupLease.close();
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
    public Mono<Void> appendStream(String sessionId, Flux<ByteBuffer> body) {
        return Mono.fromCallable(() -> openAppendBlocking(sessionId))
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(lease -> writeAll(lease, body))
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
        try (StageLease lease = lockStaged(sessionId)) {
            lease.channel.truncate(length);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public void discard(String sessionId) {
        try (StageLease lease = lockStaged(sessionId)) {
            Files.deleteIfExists(staged(sessionId));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public Flux<ByteBuffer> content(String sessionId) {
        Path file = staged(sessionId);
        return Flux.using(() -> {
                try {
                    return lockStaged(sessionId);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }, lease -> ChunkedFileStreams.stream(file), this::closeQuietly)
            .subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Set<String> sweep(Duration idle, Set<String> protectedSessions) {
        if (!Files.isDirectory(stagingDir)) {
            return Set.of();
        }
        Set<String> protectedIds = Set.copyOf(protectedSessions);
        Set<String> reclaimed = new HashSet<>();
        long cutoff = System.currentTimeMillis() - idle.toMillis();
        try (Stream<Path> entries = Files.list(stagingDir)) {
            for (Path entry : entries.toList()) {
                if (!Files.isRegularFile(entry)) {
                    continue;
                }
                String filename = entry.getFileName().toString();
                String sessionId = filename.endsWith(".staged")
                    ? filename.substring(0, filename.length() - ".staged".length()) : null;
                if (sessionId != null && protectedIds.contains(sessionId)) {
                    continue;
                }
                if (sessionId == null) {
                    if (Files.getLastModifiedTime(entry).toMillis() <= cutoff) {
                        Files.deleteIfExists(entry);
                    }
                } else if (reclaimIfIdle(entry, cutoff)) {
                    reclaimed.add(sessionId);
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return Set.copyOf(reclaimed);
    }

    private AppendLease openAppendBlocking(String sessionId) throws IOException {
        Path file = staged(sessionId);
        requireStaged(sessionId);
        FileChannel channel = openStageChannel(sessionId, file);
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                throw new StagedUploadNotFoundException(sessionId);
            }
            requireStaged(sessionId);
            channel.position(channel.size());
            return new AppendLease(channel, lock, Channels.newOutputStream(channel));
        } catch (OverlappingFileLockException busy) {
            channel.close();
            throw new StagedUploadNotFoundException(sessionId);
        } catch (IOException | RuntimeException failure) {
            try {
                channel.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private StageLease lockStaged(String sessionId) throws IOException {
        Path file = staged(sessionId);
        requireStaged(sessionId);
        FileChannel channel = openStageChannel(sessionId, file);
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                throw new StagedUploadNotFoundException(sessionId);
            }
            requireStaged(sessionId);
            return new StageLease(channel, lock);
        } catch (OverlappingFileLockException busy) {
            channel.close();
            throw new StagedUploadNotFoundException(sessionId);
        } catch (IOException | RuntimeException failure) {
            try {
                channel.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private FileChannel openStageChannel(String sessionId, Path file) throws IOException {
        try {
            return FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE);
        } catch (java.nio.file.NoSuchFileException absent) {
            throw new StagedUploadNotFoundException(sessionId);
        }
    }

    private boolean reclaimIfIdle(Path file, long cutoff) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException busy) {
                return false;
            }
            if (lock == null) {
                return false;
            }
            try {
                return Files.getLastModifiedTime(file).toMillis() <= cutoff && Files.deleteIfExists(file);
            } finally {
                lock.release();
            }
        } catch (java.nio.file.NoSuchFileException alreadyRemoved) {
            return false;
        }
    }

    private Mono<Void> writeAll(AppendLease lease, Flux<ByteBuffer> body) {
        return Flux.from(body)
            .concatMap(chunk -> Mono.<Void>fromRunnable(() -> writeChunk(lease, chunk))
                .subscribeOn(Schedulers.boundedElastic()))
            .doOnCancel(() -> closeQuietly(lease))
            .doOnError(ignored -> closeQuietly(lease))
            .then(Mono.fromRunnable(() -> closeQuietly(lease)));
    }

    private void writeChunk(AppendLease lease, ByteBuffer chunk) {
        byte[] bytes = new byte[chunk.remaining()];
        chunk.get(bytes);
        try {
            lease.output().write(bytes);
        } catch (IOException failure) {
            closeQuietly(lease);
            throw new UncheckedIOException(failure);
        }
    }

    private void closeQuietly(AppendLease lease) {
        try {
            lease.close();
        } catch (IOException ignored) {
            // Closing on teardown is best-effort; the staged file stays on disk for the session.
        }
    }

    private void closeQuietly(StageLease lease) {
        try {
            lease.close();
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

    private static class StageLease implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;
        private boolean closed;

        private StageLease(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public synchronized void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException failure = null;
            try {
                lock.release();
            } catch (IOException releaseFailure) {
                failure = releaseFailure;
            }
            try {
                channel.close();
            } catch (IOException closeFailure) {
                if (failure == null) {
                    failure = closeFailure;
                } else {
                    failure.addSuppressed(closeFailure);
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    private static final class AppendLease extends StageLease {
        private final OutputStream output;

        private AppendLease(FileChannel channel, FileLock lock, OutputStream output) {
            super(channel, lock);
            this.output = output;
        }

        private OutputStream output() {
            return output;
        }
    }

    private void recoverBlocking() throws IOException {
        if (!Files.isDirectory(stagingDir)) {
            return;
        }
        try (Stream<Path> entries = Files.list(stagingDir)) {
            for (Path entry : entries.toList()) {
                Files.deleteIfExists(entry);
            }
        }
    }
}
