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
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Infrastructure adapter implementing the {@link ReferenceStore} port as a small
 * durable reference store on the filesystem (REQ-REF-001, REQ-MVN-001).
 *
 * <p>References bind a Native Path to a Blob Digest and live under a configurable
 * data directory ({@code registry-data}/references/{repository}/{native path}).
 * Publication is atomic and create-if-absent: each reference is created with the
 * {@code CREATE_NEW} primitive so concurrent writers cannot both succeed, and if
 * any reference in a publication already exists the whole publication is rolled
 * back (no orphan artifact, no orphan sidecar). The blocking filesystem calls are
 * isolated on a dedicated scheduler.</p>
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
                Files.write(target, entry.digest().hex().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE_NEW);
                created.add(target);
            }
        } catch (java.nio.file.FileAlreadyExistsException existing) {
            // Roll back the already-created references so a rejected publication
            // never leaves partial reference state (no orphan artifact/sidecar).
            for (Path createdPath : created) {
                Files.deleteIfExists(createdPath);
            }
            throw new ReferenceExistsException(
                "reference already exists at a registry Native Path; publication rejected");
        }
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
