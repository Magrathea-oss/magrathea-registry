package dev.magrathea.registry.infrastructure;

import java.io.IOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Small local-filesystem durability primitives used before exposing atomic publications. */
final class FilesystemDurability {

    private FilesystemDurability() { }

    static void forceFile(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    static void forceDirectory(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    /** Completes the visibility-marker durability boundary even if cancellation interrupts its worker. */
    static void forceFileUninterruptibly(Path file) throws IOException {
        forceUninterruptibly(() -> forceFile(file));
    }

    static void forceDirectoryUninterruptibly(Path directory) throws IOException {
        forceUninterruptibly(() -> forceDirectory(directory));
    }

    private static void forceUninterruptibly(IoAction action) throws IOException {
        boolean interrupted = Thread.interrupted();
        try {
            while (true) {
                try {
                    action.run();
                    return;
                } catch (ClosedByInterruptException cancelledDuringForce) {
                    interrupted = true;
                    Thread.interrupted();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }

    /** Forces each directory entry below root, inclusive, after its children are created. */
    static void forceDirectoryTree(Path directory, Path root) throws IOException {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path current = directory.toAbsolutePath().normalize();
        if (!current.startsWith(normalizedRoot)) {
            throw new IOException("durability path is outside its staging directory");
        }
        while (true) {
            forceDirectory(current);
            if (current.equals(normalizedRoot)) {
                return;
            }
            current = current.getParent();
        }
    }
}
