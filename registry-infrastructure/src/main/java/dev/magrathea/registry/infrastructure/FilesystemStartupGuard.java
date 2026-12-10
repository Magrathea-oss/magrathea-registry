package dev.magrathea.registry.infrastructure;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Coordinates startup recovery with other Registry instances using the same data directory. */
final class FilesystemStartupGuard {

    @FunctionalInterface
    interface Recovery {
        void run() throws IOException;
    }

    private static final Map<Path, HeldLock> HELD = new HashMap<>();

    private FilesystemStartupGuard() { }

    /**
     * Runs recovery only when no process currently holds the corresponding shared
     * lifetime lock, then holds a shared lock until the returned lease is closed.
     * A crashed process releases its OS lock, allowing the next startup to recover.
     */
    static Lease recover(Path dataDir, String store, Recovery recovery) throws IOException {
        Objects.requireNonNull(dataDir, "dataDir");
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(recovery, "recovery");
        Path lockPath = dataDir.toAbsolutePath().normalize()
            .resolve(".registry-startup-locks").resolve(store + ".lock");
        synchronized (HELD) {
            HeldLock existing = HELD.get(lockPath);
            if (existing != null) {
                existing.references++;
                return new Lease(lockPath, existing);
            }

            Files.createDirectories(lockPath.getParent());
            FileChannel channel = FileChannel.open(lockPath,
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
            FileLock shared = null;
            try {
                FileLock exclusive = null;
                try {
                    exclusive = channel.tryLock();
                } catch (OverlappingFileLockException overlap) {
                    throw new IOException("startup recovery lock is already held in this process", overlap);
                }
                if (exclusive != null) {
                    try {
                        recovery.run();
                    } finally {
                        exclusive.release();
                    }
                }
                // If another process is recovering, this waits for that exclusive
                // lock to be released. Active processes may hold shared locks together.
                shared = channel.lock(0L, Long.MAX_VALUE, true);
                HeldLock held = new HeldLock(channel, shared);
                HELD.put(lockPath, held);
                return new Lease(lockPath, held);
            } catch (IOException | RuntimeException failure) {
                if (shared != null) {
                    try {
                        shared.release();
                    } catch (IOException releaseFailure) {
                        failure.addSuppressed(releaseFailure);
                    }
                }
                try {
                    channel.close();
                } catch (IOException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                throw failure;
            }
        }
    }

    private static void release(Path path, HeldLock expected) throws IOException {
        synchronized (HELD) {
            HeldLock current = HELD.get(path);
            if (current != expected) {
                return;
            }
            if (--current.references > 0) {
                return;
            }
            HELD.remove(path);
            IOException failure = null;
            try {
                current.lock.release();
            } catch (IOException releaseFailure) {
                failure = releaseFailure;
            }
            try {
                current.channel.close();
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

    private static final class HeldLock {
        private final FileChannel channel;
        private final FileLock lock;
        private int references = 1;

        private HeldLock(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }
    }

    static final class Lease implements AutoCloseable {
        private final Path path;
        private final HeldLock held;
        private boolean closed;

        private Lease(Path path, HeldLock held) {
            this.path = path;
            this.held = held;
        }

        @Override
        public synchronized void close() throws IOException {
            if (!closed) {
                closed = true;
                release(path, held);
            }
        }
    }
}
