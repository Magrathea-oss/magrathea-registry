package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.ReferenceEntry;
import dev.magrathea.registry.repositoryapplication.ReferenceExistsException;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Infrastructure adapter implementing the {@link ReferenceStore} port as a small
 * durable reference store on the filesystem (REQ-REF-001, REQ-MVN-001).
 *
 * <p>References bind a Native Path to a Blob Digest and live under a configurable
 * data directory ({@code registry-data}/references/{repository}/{native path}).
 * Publication is atomic and conditional: each reference is written to a temp file
 * in the same directory and atomically moved into place (create-if-absent), so a
 * reader never observes an intermediate or partial reference file and a generic
 * I/O failure or process termination cannot leave a half-written reference. The
 * whole publication is all-or-nothing: if any reference in the set conflicts,
 * every reference already published by this call is rolled back (no orphan
 * artifact, no orphan sidecar). Re-publishing an identical Digest at an existing
 * Native Path is idempotent (no-op success); a stale/different revision is
 * rejected with {@link ReferenceExistsException}. The blocking filesystem calls
 * are isolated on a dedicated scheduler.</p>
 */
public final class FilesystemReferenceStore implements ReferenceStore {

    private final Path referencesDir;

    public FilesystemReferenceStore(Path dataDir) {
        this.referencesDir = Objects.requireNonNull(dataDir, "dataDir").resolve("references");
    }

    @Override
    public Mono<Void> publish(String repositoryId, List<ReferenceEntry> entries) {
        return Mono.fromCallable(() -> {
            publishBlocking(repositoryId, entries);
            return (Void) null;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private void publishBlocking(String repositoryId, List<ReferenceEntry> entries) throws IOException {
        List<Path> created = new ArrayList<>();
        try {
            for (ReferenceEntry entry : entries) {
                Path target = resolveReference(repositoryId, entry.path());
                Files.createDirectories(target.getParent());
                byte[] content = entry.digest().hex().getBytes(StandardCharsets.UTF_8);
                if (Files.exists(target)) {
                    // Existing reference: idempotent only when the existing Digest
                    // is identical (same content at the same Native Path); a
                    // stale/different revision is rejected (409).
                    String existingHex = readExisting(target);
                    if (existingHex.equals(entry.digest().hex())) {
                        continue; // idempotent identical duplicate
                    }
                    throw stale(target);
                }
                // Atomic create-if-absent: write to a temp file, then atomically
                // move into place so readers never observe a partial reference.
                Path temp = Files.createTempFile(target.getParent(), "ref-", ".tmp");
                boolean published = false;
                try {
                    Files.write(temp, content);
                    try {
                        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                        published = true;
                    } catch (java.nio.file.FileAlreadyExistsException raced) {
                        // A concurrent writer won the create race; treat the
                        // existing Digest as idempotent if identical, else stale.
                        String existingHex = readExisting(target);
                        if (!existingHex.equals(entry.digest().hex())) {
                            throw stale(target);
                        }
                    }
                } finally {
                    Files.deleteIfExists(temp);
                }
                if (published) {
                    created.add(target);
                }
            }
        } catch (IOException | RuntimeException failure) {
            // Roll back every reference published by this call so a rejected
            // publication never leaves partial reference state (no orphan
            // artifact/sidecar). This covers generic I/O failure and stale-revision
            // conflicts, not only FileAlreadyExistsException.
            for (Path createdPath : created) {
                Files.deleteIfExists(createdPath);
            }
            throw failure;
        }
    }

    private ReferenceExistsException stale(Path target) {
        return new ReferenceExistsException(
            "a different revision is already published at this registry Native Path; publication rejected (409)");
    }

    private String readExisting(Path target) throws IOException {
        return new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
    }

    @Override
    public Mono<Digest> resolve(String repositoryId, NativePath path) {
        return Mono.fromCallable(() -> resolveBlocking(repositoryId, path))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private Digest resolveBlocking(String repositoryId, NativePath path) throws IOException {
        Path target = resolveReference(repositoryId, path);
        if (!Files.exists(target)) {
            return null;
        }
        String hex = new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
        return new Digest(hex);
    }

    private Path resolveReference(String repositoryId, NativePath path) {
        return resolveSafely(referencesDir, repositoryId, path);
    }

    /**
     * Resolves segments under {@code root} after normalizing "." and ".." and
     * rejects any segment that would escape the data directory.
     */
    private Path resolveSafely(Path root, String repositoryId, NativePath path) {
        Path base = root.toAbsolutePath().normalize();
        Path resolved = base.resolve(repositoryId);
        for (String segment : path.segments()) {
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
