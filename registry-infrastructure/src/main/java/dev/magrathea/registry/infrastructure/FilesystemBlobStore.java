package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.RepositoryRef;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.ImmutableBlobException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/**
 * Infrastructure adapter implementing the {@link BlobStore} port as an immutable
 * document store on the filesystem (REQ-MVN-001).
 *
 * <p>Blobs are keyed by repository + Native Path under a configurable data
 * directory (e.g. {@code registry-data}). Writes are immutable: an existing
 * target is rejected with {@link ImmutableBlobException} and content is made
 * visible only via an atomic move so a partially-written Blob is never exposed.
 * The adapter delegates digest computation to the {@link DigestCalculator} port
 * and isolates the blocking filesystem calls on a dedicated scheduler.</p>
 */
public final class FilesystemBlobStore implements BlobStore {

    private final Path dataDir;
    private final DigestCalculator digestCalculator;

    public FilesystemBlobStore(Path dataDir, DigestCalculator digestCalculator) {
        this.dataDir = Objects.requireNonNull(dataDir, "dataDir");
        this.digestCalculator = Objects.requireNonNull(digestCalculator, "digestCalculator");
    }

    @Override
    public Mono<Digest> store(RepositoryRef repository, NativePath path, byte[] bytes) {
        return Mono.fromCallable(() -> writeBlocking(repository, path, bytes))
            .subscribeOn(Schedulers.boundedElastic())
            .then(digestCalculator.compute(bytes));
    }

    private Void writeBlocking(RepositoryRef repository, NativePath path, byte[] bytes) throws IOException {
        Path target = resolve(repository, path);
        if (Files.exists(target)) {
            throw new ImmutableBlobException("immutable blob already exists at " + target);
        }
        Files.createDirectories(target.getParent());
        Path temp = target.resolveSibling(target.getFileName() + ".tmp-" + System.nanoTime());
        Files.write(temp, bytes);
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        return null;
    }

    @Override
    public Mono<byte[]> read(RepositoryRef repository, NativePath path) {
        return Mono.fromCallable(() -> readBlocking(repository, path))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private byte[] readBlocking(RepositoryRef repository, NativePath path) throws IOException {
        Path target = resolve(repository, path);
        if (!Files.exists(target)) {
            return null;
        }
        return Files.readAllBytes(target);
    }

    private Path resolve(RepositoryRef repository, NativePath path) {
        Path repoRoot = dataDir.resolve(repository.path().toString());
        return repoRoot.resolve(path.toString());
    }
}
