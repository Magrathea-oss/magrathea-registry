package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
