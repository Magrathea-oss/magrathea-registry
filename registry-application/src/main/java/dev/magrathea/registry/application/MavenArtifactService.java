package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.RepositoryRef;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Application use case for hosted Maven release artifact storage by Native Path
 * (REQ-MVN-001).
 *
 * <p>On store the use case computes the Registry Digest of the artifact via the
 * {@link DigestCalculator} port (never trusting a client-supplied checksum),
 * stores the immutable Blob under its Native Path via the {@link BlobStore}
 * port, and writes a checksum sidecar derived from the Registry-computed Digest.
 * On read it resolves the Native Path to the stored bytes. The computed Digest
 * and sidecar are returned to the caller.</p>
 *
 * <p>This service contains no domain rules (the registry-domain {@code Digest}
 * invariants own those) and performs no wire-format construction; it only
 * orchestrates the ports. Reactive cardinality is preserved: {@code Mono} for
 * 0..1 results, and no production chain blocks or subscribes.</p>
 */
public final class MavenArtifactService {

    private final BlobStore blobStore;
    private final DigestCalculator digestCalculator;

    public MavenArtifactService(BlobStore blobStore, DigestCalculator digestCalculator) {
        this.blobStore = Objects.requireNonNull(blobStore, "blobStore");
        this.digestCalculator = Objects.requireNonNull(digestCalculator, "digestCalculator");
    }

    /**
     * Stores the artifact bytes as an immutable Blob at {@code path} in the
     * repository, computes the Registry Digest, and writes the checksum sidecar.
     *
     * @param repositoryId the repository id (e.g. {@code "team-releases"})
     * @param path         the artifact Native Path within the repository
     * @param bytes        the artifact bytes
     * @return a {@code Mono} resolving to the computed Digest and sidecar (0..1)
     */
    public Mono<MavenArtifactStoreResult> store(String repositoryId, NativePath path, byte[] bytes) {
        return repositoryRef(repositoryId)
            .flatMap(repo -> digestCalculator.compute(bytes)
                .flatMap(computed -> {
                    String sidecar = sidecarContent(computed, path);
                    byte[] sidecarBytes = sidecar.getBytes(StandardCharsets.UTF_8);
                    // Store the artifact Blob first, then the sidecar, so a rejected
                    // immutable write never leaves a sidecar without its artifact.
                    return blobStore.store(repo, path, bytes)
                        .then(blobStore.store(repo, sidecarPath(path), sidecarBytes))
                        .map(ignored -> new MavenArtifactStoreResult(computed, sidecar));
                }));
    }

    /**
     * Reads the artifact Blob addressed by {@code path} in the repository.
     *
     * @param repositoryId the repository id
     * @param path         the artifact Native Path
     * @return a {@code Mono} resolving to the stored bytes, or completing empty
     *         (0..1) when no Blob exists at the Native Path
     */
    public Mono<byte[]> read(String repositoryId, NativePath path) {
        return repositoryRef(repositoryId).flatMap(repo -> blobStore.read(repo, path));
    }

    /**
     * Reads the checksum sidecar for the artifact at {@code path}.
     *
     * @param repositoryId the repository id
     * @param path         the artifact Native Path
     * @return a {@code Mono} resolving to the sidecar bytes, or completing empty
     *         (0..1) when no sidecar exists
     */
    public Mono<byte[]> readSidecar(String repositoryId, NativePath path) {
        return repositoryRef(repositoryId).flatMap(repo -> blobStore.read(repo, sidecarPath(path)));
    }

    /**
     * Builds the {@link RepositoryRef} identity for a repository: its Native Path
     * is the repository id and its registry digest is the Registry-computed SHA-256
     * of the repository's Native Path (deterministic, never client-supplied).
     */
    private Mono<RepositoryRef> repositoryRef(String repositoryId) {
        NativePath repoPath = new NativePath(List.of(repositoryId));
        return digestCalculator.compute(repositoryId.getBytes(StandardCharsets.UTF_8))
            .map(repoDigest -> new RepositoryRef(repoPath, repoDigest));
    }

    /**
     * The Maven checksum sidecar path for an artifact: the artifact Native Path
     * with {@code ".sha256"} appended to its final segment.
     */
    private NativePath sidecarPath(NativePath path) {
        List<String> segments = path.segments();
        List<String> withSidecar = new ArrayList<>(segments.subList(0, segments.size() - 1));
        withSidecar.add(segments.get(segments.size() - 1) + ".sha256");
        return new NativePath(withSidecar);
    }

    /**
     * Deterministic Maven checksum sidecar content: {@code "<hex>  <basename>"},
     * derived solely from the Registry-computed Digest.
     */
    private String sidecarContent(Digest computed, NativePath path) {
        String basename = path.segments().get(path.segments().size() - 1);
        return computed.hex() + "  " + basename;
    }
}
