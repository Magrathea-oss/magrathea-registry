package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Infrastructure adapter implementing the {@link BlobStore} port as an immutable,
 * content-addressed blob store on the filesystem (REQ-CAS-001, REQ-MVN-001).
 *
 * <p>Blobs are addressed by their Registry-computed Digest under a configurable
 * data directory (e.g. {@code registry-data}/blobs). Writes are content-addressed
 * and create-if-absent: identical content whose Digest already exists is
 * deduplicated (the existing Blob is returned), and an existing Digest address is
 * never overwritten. The blocking filesystem calls are isolated on a dedicated
 * scheduler.</p>
 */
public final class FilesystemBlobStore implements BlobStore {

    private final Path blobsDir;

    public FilesystemBlobStore(Path dataDir) {
        this.blobsDir = Objects.requireNonNull(dataDir, "dataDir").resolve("blobs");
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
        try {
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW);
        } catch (java.nio.file.FileAlreadyExistsException existing) {
            // Content-addressed dedup: identical content whose Digest already
            // exists returns the existing Blob; an existing Digest address is
            // never overwritten.
        }
    }

    @Override
    public Mono<byte[]> read(Digest digest) {
        return Mono.fromCallable(() -> readBlocking(digest))
            .subscribeOn(Schedulers.boundedElastic());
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
