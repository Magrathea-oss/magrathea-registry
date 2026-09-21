package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.repositoryapplication.AlevelMetadataGenerator;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.ChecksumSidecarGenerator;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.ProtocolBehavior;
import dev.magrathea.registry.repositoryapplication.ReferenceEntry;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Application use case for hosted artifact storage by Native Path (REQ-MVN-001),
 * package-manager-neutral and driven by the compiled profile.
 *
 * <p>On store the use case gates that the repository is configured and hosted
 * (consulting the {@link RepositoryRegistry}), computes the Registry Digest via
 * the {@link DigestCalculator} port (never trusting a client-supplied checksum),
 * stores the artifact as a digest-addressed immutable Blob, generates the checksum
 * sidecar and A-level metadata through their ports, stores those documents as
 * Blobs, and atomically publishes the Native Path references. On read it resolves
 * the Native Path to its Digest then fetches the Blob.</p>
 *
 * <p>This service contains no domain rules and performs no wire-format
 * construction; the sidecar/metadata suffixes and content are driven by the
 * profile-carried {@link ProtocolBehavior} and delegated to the ports. Reactive
 * cardinality is preserved: {@code Mono} for 0..1 results, no production chain
 * blocks or subscribes.</p>
 */
public final class HostedArtifactService {

    private final RepositoryRegistry registry;
    private final BlobStore blobStore;
    private final ReferenceStore referenceStore;
    private final DigestCalculator digestCalculator;
    private final ChecksumSidecarGenerator sidecarGenerator;
    private final AlevelMetadataGenerator metadataGenerator;

    public HostedArtifactService(RepositoryRegistry registry, BlobStore blobStore,
            ReferenceStore referenceStore, DigestCalculator digestCalculator,
            ChecksumSidecarGenerator sidecarGenerator, AlevelMetadataGenerator metadataGenerator) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.blobStore = Objects.requireNonNull(blobStore, "blobStore");
        this.referenceStore = Objects.requireNonNull(referenceStore, "referenceStore");
        this.digestCalculator = Objects.requireNonNull(digestCalculator, "digestCalculator");
        this.sidecarGenerator = Objects.requireNonNull(sidecarGenerator, "sidecarGenerator");
        this.metadataGenerator = Objects.requireNonNull(metadataGenerator, "metadataGenerator");
    }

    /**
     * Stores the artifact bytes at {@code path} in a hosted repository: gates
     * repository existence and hosted kind, stores the artifact as a
     * digest-addressed immutable Blob, generates and stores the checksum sidecar
     * and A-level metadata, and atomically publishes all Native Path references.
     *
     * @param repositoryId the repository id
     * @param path         the artifact Native Path within the repository
     * @param bytes        the artifact bytes
     * @return a {@code Mono} resolving to the computed Digest, sidecar, and
     *         metadata (0..1); errors with {@link RepositoryNotFoundException} or
     *         {@link UnsupportedRepositoryKindException} on an unconfigured or
     *         non-hosted repository
     */
    public Mono<HostedArtifactStoreResult> store(String repositoryId, NativePath path, byte[] bytes) {
        return Mono.defer(() -> {
            Repository repository = requireHosted(repositoryId);
            ProtocolBehavior protocol = repository.protocol();
            String basename = path.segments().get(path.segments().size() - 1);
            NativePath sidecarPath = appendSuffix(path, protocol.checksumSidecarSuffix());
            NativePath metadataPath = appendSuffix(path, protocol.metadataSuffix());

            return digestCalculator.compute(bytes)
                .flatMap(artifactDigest -> blobStore.store(artifactDigest, bytes)
                    .then(generateAndStoreDocs(artifactDigest, basename, path)
                        .flatMap(docs -> publish(repositoryId, path, sidecarPath, metadataPath,
                            artifactDigest, docs))));
        });
    }

    /**
     * Generates and stores the checksum sidecar and A-level metadata as Blobs,
     * returning their digests and content.
     */
    private Mono<StoredDocs> generateAndStoreDocs(Digest artifactDigest, String basename, NativePath path) {
        return sidecarGenerator.generate(artifactDigest, basename)
            .flatMap(this::storeContent)
            .flatMap(sidecar -> metadataGenerator.generate(artifactDigest, path)
                .flatMap(this::storeContent)
                .map(metadata -> new StoredDocs(sidecar.digest(), sidecar.content(),
                    metadata.digest(), metadata.content())));
    }

    /**
     * Atomically publishes the artifact, sidecar, and metadata references and
     * resolves to the store result.
     */
    private Mono<HostedArtifactStoreResult> publish(String repositoryId, NativePath path, NativePath sidecarPath,
            NativePath metadataPath, Digest artifactDigest, StoredDocs docs) {
        return referenceStore.publish(repositoryId, List.of(
                new ReferenceEntry(path, artifactDigest),
                new ReferenceEntry(sidecarPath, docs.sidecarDigest()),
                new ReferenceEntry(metadataPath, docs.metadataDigest())))
            .then(Mono.just(new HostedArtifactStoreResult(artifactDigest,
                new String(docs.sidecarContent(), StandardCharsets.UTF_8),
                new String(docs.metadataContent(), StandardCharsets.UTF_8))));
    }

    /**
     * Reads the document addressed by {@code path}: resolves the Native Path to
     * its Digest then fetches the immutable Blob.
     *
     * @param repositoryId the repository id
     * @param path         the Native Path (artifact, checksum sidecar, or metadata)
     * @return a {@code Mono} resolving to the stored bytes, or completing empty
     *         (0..1) when no Reference exists at the Native Path
     */
    public Mono<byte[]> read(String repositoryId, NativePath path) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, path)
                .flatMap(blobStore::read);
        });
    }

    /**
     * Reads the document addressed by {@code path} together with its
     * Registry-computed Digest and stored content length, so a serving route can
     * report the artifact identity without recomputing it (REQ-HF-001).
     *
     * @param repositoryId the repository id
     * @param path         the Native Path
     * @return a {@code Mono} resolving to the {@link HostedArtifactReadResult}
     *         (0..1), or completing empty when no Reference exists at the Native
     *         Path
     */
    public Mono<HostedArtifactReadResult> readResolved(String repositoryId, NativePath path) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, path)
                .flatMap(digest -> blobStore.size(digest)
                    .flatMap(size -> blobStore.read(digest)
                        .map(bytes -> new HostedArtifactReadResult(digest, size, bytes))));
        });
    }

    /**
     * Resolves the stored identity of the document addressed by {@code path} without
     * loading its content, so a serving route can report the content length and the
     * content range total before streaming the bytes (REQ-PAC-001).
     *
     * @param repositoryId the repository id
     * @param path         the Native Path
     * @return a {@code Mono} resolving to the {@link HostedArtifactStreamMetadata}
     *         (0..1), or completing empty when no Reference exists at the Native
     *         Path
     */
    public Mono<HostedArtifactStreamMetadata> readStreamMetadata(String repositoryId, NativePath path) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, path)
                .flatMap(digest -> blobStore.size(digest)
                    .map(size -> new HostedArtifactStreamMetadata(digest, size)));
        });
    }

    /**
     * Streams the stored bytes of the document addressed by {@code path} in the byte
     * range {@code [offset, offset+length)} without materializing the whole content
     * in memory (REQ-PAC-001).
     *
     * @param repositoryId the repository id
     * @param path         the Native Path
     * @param offset       the first byte of the range (0-based, inclusive)
     * @param length       the number of bytes to stream
     * @return a {@code Flux} of chunked byte buffers covering exactly the requested
     *         range (0..N); an absent document completes empty
     */
    public Flux<ByteBuffer> readStream(String repositoryId, NativePath path, long offset, long length) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, path)
                .flatMap(digest -> Mono.just(blobStore.readStream(digest, offset, length)));
        }).flatMapMany(flux -> flux);
    }

    /**
     * Classifies a Native Path for routing: artifact, checksum sidecar, metadata,
     * or an absent repository.
     *
     * @param repositoryId the repository id
     * @param path         the Native Path to classify
     * @return a {@code Mono} resolving to the {@link PathKind} (0..1)
     */
    public Mono<PathKind> classifyPath(String repositoryId, NativePath path) {
        return Mono.defer(() -> {
            Repository repository = registry.find(repositoryId).orElse(null);
            if (repository == null) {
                return Mono.just(PathKind.ABSENT_REPOSITORY);
            }
            ProtocolBehavior protocol = repository.protocol();
            if (endsWithSuffix(path, protocol.checksumSidecarSuffix())) {
                return Mono.just(PathKind.CHECKSUM_SIDECAR);
            }
            if (endsWithSuffix(path, protocol.metadataSuffix())) {
                return Mono.just(PathKind.METADATA);
            }
            return Mono.just(PathKind.ARTIFACT);
        });
    }

    /**
     * Reports whether a Native Path is a Registry-owned document (checksum sidecar
     * or A-level metadata) that a client may not write (REQ-MVN-001).
     *
     * @param repositoryId the repository id
     * @param path         the Native Path to check
     * @return a {@code Mono} resolving to {@code true} when the path is a
     *         Registry-owned document for a configured repository (0..1)
     */
    public Mono<Boolean> isRegistryOwnedPath(String repositoryId, NativePath path) {
        return Mono.defer(() -> {
            Repository repository = registry.find(repositoryId).orElse(null);
            if (repository == null) {
                return Mono.just(false);
            }
            ProtocolBehavior protocol = repository.protocol();
            return Mono.just(endsWithSuffix(path, protocol.checksumSidecarSuffix())
                || endsWithSuffix(path, protocol.metadataSuffix()));
        });
    }

    private Repository requireHosted(String repositoryId) {
        Repository repository = registry.find(repositoryId)
            .orElseThrow(() -> new RepositoryNotFoundException(repositoryId));
        if (!(repository.kind() instanceof RepositoryKind.Hosted)) {
            throw new UnsupportedRepositoryKindException(repositoryId, repository.kind());
        }
        return repository;
    }

    private Mono<StoredContent> storeContent(byte[] content) {
        return digestCalculator.compute(content)
            .flatMap(digest -> blobStore.store(digest, content)
                .map(ignored -> new StoredContent(digest, content)));
    }

    private NativePath appendSuffix(NativePath path, String suffix) {
        List<String> segments = path.segments();
        List<String> withSuffix = new ArrayList<>(segments.subList(0, segments.size() - 1));
        withSuffix.add(segments.get(segments.size() - 1) + suffix);
        return new NativePath(withSuffix);
    }

    private boolean endsWithSuffix(NativePath path, String suffix) {
        String last = path.segments().get(path.segments().size() - 1);
        return last.endsWith(suffix);
    }

    private record StoredContent(Digest digest, byte[] content) { }

    private record StoredDocs(Digest sidecarDigest, byte[] sidecarContent,
            Digest metadataDigest, byte[] metadataContent) { }
}
