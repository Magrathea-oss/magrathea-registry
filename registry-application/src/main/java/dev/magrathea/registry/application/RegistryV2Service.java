package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.ReferenceEntry;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * Application orchestration for hosted Docker/OCI Registry V2 operations
 * (REQ-OCI-001). Uploads use transient sessions, content uses the shared immutable
 * CAS, and visibility is resolved through Repository/image-scoped references.
 * Manifest representations and tag pages use those published references, not
 * a separate in-memory visibility index. The V2 API is available only when the
 * compiled Repository protocol behavior declares the corresponding capability.
 *
 * <p>Reactive cardinality is preserved: {@code Mono<T>} for 0..1 and {@code
 * Flux<T>} for 0..N. No {@code block()}/{@code subscribe()} appears in any
 * request chain; the runtime boundary subscribes. No domain rules live here —
 * this is application orchestration over the application ports.</p>
 */
public final class RegistryV2Service {

    /** Protocol capability required by the Registry V2 routes. */
    public static final String API_CAPABILITY = "registry-v2";

    /** Protocol version advertised by the Registry V2 API version check. */
    public static final String API_VERSION = "registry/2.0";

    /** Default declared upload capacity of an Upload Session: 16 GiB. */
    private static final long DEFAULT_MAX_UPLOAD_SIZE = 16L * 1024 * 1024 * 1024;

    private final RepositoryRegistry registry;
    private final BlobStore blobStore;
    private final ReferenceStore referenceStore;
    private final DigestCalculator digestCalculator;
    private final RegistryV2UploadSessionStore sessionStore;
    private final long maxUploadSize;

    public RegistryV2Service(RepositoryRegistry registry, BlobStore blobStore,
            ReferenceStore referenceStore, DigestCalculator digestCalculator,
            RegistryV2UploadSessionStore sessionStore) {
        this(registry, blobStore, referenceStore, digestCalculator, sessionStore,
            DEFAULT_MAX_UPLOAD_SIZE);
    }

    /**
     * @param maxUploadSize the declared upload capacity an Upload Session may
     *            accumulate, enforced on the staged byte count rather than on request
     *            memory
     */
    public RegistryV2Service(RepositoryRegistry registry, BlobStore blobStore,
            ReferenceStore referenceStore, DigestCalculator digestCalculator,
            RegistryV2UploadSessionStore sessionStore, long maxUploadSize) {
        this.registry = registry;
        this.blobStore = blobStore;
        this.referenceStore = referenceStore;
        this.digestCalculator = digestCalculator;
        this.sessionStore = sessionStore;
        this.maxUploadSize = maxUploadSize;
    }

    /** The Registry V2 API version (the {@code /v2/} API version check). */
    public Mono<String> apiVersion() {
        return Mono.just(API_VERSION);
    }

    /**
     * Starts a blob upload session for the given repository and image path.
     *
     * @param repositoryId the mounted repository id
     * @param imagePath    the image path within the repository
     * @return a {@code Mono} resolving to the upload session id (0..1)
     */
    public Mono<String> startUpload(String repositoryId, String imagePath) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return sessionStore.start(repositoryId, imagePath);
        });
    }

    /**
     * Mounts a Blob already published by another hosted Repository, adding only a
     * Repository-scoped reference for the target image path. Shared CAS content is
     * neither copied nor removed.
     *
     * @param digest           the Digest the client asks to mount
     * @param fromRepositoryId the source Repository that must already publish the Blob
     * @param fromImagePath    the source image path the Blob is addressed under
     * @return a {@code Mono} resolving to the mounted Digest (0..1), or completing
     *         empty when the Digest is malformed, the source Repository is not a
     *         mounted hosted Repository, or the source Blob is absent; the
     *         transport then starts an ordinary Upload Session
     */
    public Mono<RegistryV2UploadResult> mountBlob(String repositoryId, String imagePath,
            String digest, String fromRepositoryId, String fromImagePath) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            if (digest == null || fromRepositoryId == null || fromImagePath == null
                    || fromImagePath.isBlank() || !digest.matches("sha256:[0-9a-f]{64}")) {
                return Mono.empty();
            }
            String hex = hexOf(digest);
            return Mono.justOrEmpty(registry.find(fromRepositoryId))
                .filter(source -> source.kind() instanceof RepositoryKind.Hosted)
                .flatMap(source -> referenceStore.resolve(fromRepositoryId, blobPath(fromImagePath, hex))
                    .filter(stored -> stored.hex().equals(hex))
                    .flatMap(stored -> referenceStore.publish(repositoryId,
                            List.of(new ReferenceEntry(blobPath(imagePath, stored.hex()), stored)))
                        .thenReturn(new RegistryV2UploadResult(stored))));
        });
    }

    /**
     * Appends a streamed chunk to the staged content of an upload session and returns
     * the accumulated offset. The chunk body is streamed into the staged resource behind
     * a session claim, so the request body is never materialized, and the declared range
     * is verified against the bytes that arrived rather than against a pre-read length.
     * The staged byte count is the capacity decision: a chunk that would exceed the
     * declared capacity cancels the request body, discards the session and publishes
     * nothing, and a range that does not match rolls the staged resource back to the
     * accepted prefix so the session stays resumable.
     *
     * @param uploadId the upload session id
     * @param chunk    the streamed request body of the PATCH (0..N)
     * @return a {@code Mono} resolving to the accumulated byte count (0..1)
     */
    public Mono<Long> appendChunk(String repositoryId, String imagePath, String uploadId,
            Flux<ByteBuffer> chunk, RegistryV2UploadSessionStore.ChunkRange range) {
        return Mono.usingWhen(sessionStore.beginChunk(repositoryId, imagePath, uploadId, range),
            append -> appendChunkBody(append, chunk, range),
            append -> rollback(append));
    }

    /**
     * Stages one claimed chunk append. The capacity guard bounds the streamed body by
     * the declared capacity counted from the accepted prefix, so the staged byte count
     * cannot pass it, and a breach discards the session instead of leaving the oversized
     * content staged.
     */
    private Mono<Long> appendChunkBody(RegistryV2UploadSessionStore.ChunkAppend append,
            Flux<ByteBuffer> chunk, RegistryV2UploadSessionStore.ChunkRange range) {
        Flux<ByteBuffer> bounded = UploadCapacity.limit(chunk, maxUploadSize, maxUploadSize,
            append.offset());
        return append.append(bounded, range)
            .onErrorResume(ArtifactTooLargeException.class, breach -> {
                append.abandon();
                return Mono.error(breach);
            })
            .then(Mono.fromCallable(append::stagedSize));
    }

    public Mono<Long> uploadOffset(String repositoryId, String imagePath, String uploadId) {
        return sessionStore.offset(repositoryId, imagePath, uploadId);
    }

    public Mono<Void> cancelUpload(String repositoryId, String imagePath, String uploadId) {
        return sessionStore.cancel(repositoryId, imagePath, uploadId);
    }

    /**
     * Commits an upload session: stages the streamed final body behind the accepted
     * chunks, computes the Registry digest of the staged content without materializing
     * it, verifies it against the client-supplied digest, and stores the immutable Blob
     * plus its reference by streaming the staged resource into the content-addressed
     * store.
     *
     * <p>The final PUT body is streamed, so a monolithic upload - the shape a client
     * sends when it PUTs the whole Blob in one request - is never resident in memory.
     * A body that crosses the declared capacity cancels the upstream read, discards the
     * session and publishes nothing. A digest mismatch rolls the staged resource back to
     * the accepted prefix, so the session stays resumable.</p>
     *
     * @param uploadId     the upload session id
     * @param clientDigest the client-supplied digest (e.g. {@code sha256:...})
     * @param finalChunk   the streamed request body of the final PUT (0..N)
     * @return a {@code Mono} resolving to the committed Blob digest (0..1);
     *         errors with {@link RegistryV2DigestMismatchException} on a mismatch
     */
    public Mono<RegistryV2UploadResult> commitUpload(String repositoryId, String imagePath,
            String uploadId, String clientDigest, Flux<ByteBuffer> finalChunk,
            RegistryV2UploadSessionStore.ChunkRange range) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return Mono.usingWhen(sessionStore.beginCommit(repositoryId, imagePath, uploadId, range),
                commit -> commitBody(commit, repositoryId, imagePath, clientDigest, range, finalChunk),
                commit -> rollback(commit));
        });
    }

    /**
     * Stages and publishes one claimed commit. The capacity guard bounds the streamed
     * final body by what the declared capacity still allows, so the staged byte count
     * cannot pass it, and a breach abandons the session instead of leaving the
     * oversized content staged.
     */
    private Mono<RegistryV2UploadResult> commitBody(RegistryV2UploadSessionStore.Commit commit,
            String repositoryId, String imagePath, String clientDigest,
            RegistryV2UploadSessionStore.ChunkRange range, Flux<ByteBuffer> finalChunk) {
        long accepted = commit.stagedSize();
        Flux<ByteBuffer> bounded = UploadCapacity.limit(finalChunk, maxUploadSize, maxUploadSize, accepted);
        return commit.appendFinal(bounded, range)
            .onErrorResume(ArtifactTooLargeException.class, breach -> {
                commit.abandon();
                return Mono.error(breach);
            })
            .then(Mono.defer(() -> publishStaged(commit, repositoryId, imagePath, clientDigest)))
            .doOnSuccess(ignored -> commit.published());
    }

    private Mono<RegistryV2UploadResult> publishStaged(RegistryV2UploadSessionStore.Commit commit,
            String repositoryId, String imagePath, String clientDigest) {
        return digestCalculator.computeStreamed(commit.content())
            .flatMap(computed -> {
                String expected = "sha256:" + computed.hex();
                if (!expected.equals(clientDigest)) {
                    return Mono.error(new RegistryV2DigestMismatchException(expected, clientDigest));
                }
                return blobStore.storeStreamed(commit.content())
                    .flatMap(stored -> referenceStore.publish(repositoryId,
                        List.of(new ReferenceEntry(blobPath(imagePath, stored.hex()), stored)))
                        .thenReturn(new RegistryV2UploadResult(stored)));
            });
    }

    private Mono<Void> rollback(AutoCloseable claim) {
        return Mono.fromRunnable(() -> {
            try {
                claim.close();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        })
            .subscribeOn(Schedulers.boundedElastic())
            .then();
    }

    /** Bounded catalog page projection over Repositories with Registry V2 capability. */
    public record CatalogPage(List<String> repositories, boolean hasMore) {
        public CatalogPage {
            repositories = List.copyOf(repositories);
        }
    }

    /**
     * Lists hosted Repositories declaring the Registry V2 API capability in
     * lexical order, bounded to one page. The catalog reflects the enabled V2
     * Repository set, not only repositories that already hold content.
     *
     * @param size  the requested page size, 1..1000
     * @param after the last repository id of the previous page, empty for the first page
     * @return a {@code Mono} resolving to one bounded catalog page (0..1)
     */
    public Mono<CatalogPage> catalogPage(int size, String after) {
        return Mono.fromSupplier(() -> {
            if (size < 1 || size > 1000) {
                throw new IllegalArgumentException("Catalog page size must be between 1 and 1000");
            }
            List<String> mounted = registry.ids().stream()
                .filter(id -> registry.find(id)
                    .map(repository -> repository.kind() instanceof RepositoryKind.Hosted
                        && repository.protocol().apiCapabilities().contains(API_CAPABILITY))
                    .orElse(false))
                .toList();
            int from = 0;
            if (!after.isEmpty()) {
                int index = Collections.binarySearch(mounted, after);
                from = index < 0 ? -(index + 1) : index + 1;
            }
            List<String> page = mounted.subList(from, Math.min(mounted.size(), from + size));
            return new CatalogPage(page, mounted.size() > from + page.size());
        });
    }

    /**
     * Reads the Blob addressed by digest for the given repository and image path.
     *
     * @param repositoryId the mounted repository id
     * @param imagePath    the image path within the repository
     * @param digest       the Blob digest (e.g. {@code sha256:...})
     * @return a {@code Mono} resolving to the Blob bytes, or completing empty
     *         (0..1) when the Blob is absent
     */
    public Mono<byte[]> readBlob(String repositoryId, String imagePath, String digest) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, blobPath(imagePath, hexOf(digest)))
                .flatMap(blobStore::read);
        });
    }

    /**
     * Streams a span of the stored content addressed by its published Digest, in
     * bounded buffers, so a Blob read and a byte-range resume do not need the whole
     * object resident.
     *
     * @param digest the Registry-computed Digest of the published Blob
     * @param offset the first byte to serve
     * @param length the number of bytes to serve
     * @return a cold {@code Flux} of byte buffers (0..N); empty when the Blob is absent
     */
    public Flux<ByteBuffer> readBlobStream(Digest digest, long offset, long length) {
        return blobStore.readStream(digest, offset, length);
    }

    /**
     * Resolves a Blob address to the Registry-computed digest stored in its
     * repository-scoped reference, rather than echoing the request's digest.
     *
     * @return a {@code Mono} containing the stored digest, or empty when the
     *         repository/image address has no published reference (0..1)
     */
    public Mono<Digest> blobDigest(String repositoryId, String imagePath, String digest) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, blobPath(imagePath, hexOf(digest)));
        });
    }

    /** Immutable metadata projection, with no body allocation or independent visibility state. */
    public record BlobMetadata(Digest digest, long size) { }

    public Mono<BlobMetadata> blobMetadata(String repositoryId, String imagePath, String digest) {
        return blobDigest(repositoryId, imagePath, digest)
            .flatMap(stored -> blobStore.size(stored).map(size -> new BlobMetadata(stored, size)));
    }

    /**
     * Reports whether a Blob addressed by digest exists for the repository and
     * image path.
     *
     * @return a {@code Mono} resolving to {@code true} when the Blob exists (0..1)
     */
    public Mono<Boolean> blobExists(String repositoryId, String imagePath, String digest) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, blobPath(imagePath, hexOf(digest)))
                .map(ignored -> true)
                .defaultIfEmpty(false);
        });
    }

    /**
     * Stores a manifest document addressed by ref (tag or digest) for the given
     * repository and image path, and records the tag for listing.
     *
     * @param repositoryId      the mounted repository id
     * @param imagePath         the image path within the repository
     * @param ref               the manifest ref (tag or digest)
     * @param bytes             the manifest bytes
     * @param referencedBlobs   the descriptors the document declares as Blob references
     * @param referencedManifests the descriptors the document declares as child Manifest references
     * @return a {@code Mono} resolving to the manifest content digest (0..1)
     */
    public Mono<RegistryV2ManifestResult> putManifest(String repositoryId, String imagePath,
            String ref, String mediaType, byte[] bytes, Optional<Digest> requestedRevision,
            List<ManifestDescriptor> referencedBlobs, List<ManifestDescriptor> referencedManifests) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            byte[] typeBytes = mediaType.getBytes(StandardCharsets.UTF_8);
            NativePath target = manifestPath(imagePath, ref);
            Mono<Optional<Digest>> revision = requestedRevision.isPresent() ? Mono.just(requestedRevision)
                : referenceStore.resolve(repositoryId, target).map(Optional::of).defaultIfEmpty(Optional.empty());
            return revision.flatMap(expectedRevision -> digestCalculator.compute(bytes)
                .flatMap(digest -> {
                    String computed = "sha256:" + digest.hex();
                    if (ref.contains(":") && !ref.equals(computed)) {
                        return Mono.error(new RegistryV2DigestMismatchException(computed, ref));
                    }
                    return requirePublishedDescriptors(repositoryId, imagePath, referencedBlobs,
                        referencedManifests)
                    .then(digestCalculator.compute(typeBytes)
                        .flatMap(typeDigest -> blobStore.store(digest, bytes)
                            .then(blobStore.store(typeDigest, typeBytes))
                            .then(referenceStore.publishConditional(repositoryId,
                                List.of(new ReferenceEntry(target, digest),
                                    new ReferenceEntry(manifestPath(imagePath, "sha256:" + digest.hex()), digest),
                                    new ReferenceEntry(manifestTypePath(imagePath, digest), typeDigest)),
                                target, expectedRevision))
                            .thenReturn(new RegistryV2ManifestResult(digest))));
                }));
        });
    }

    /**
     * Verifies that every descriptor a Manifest document declares is already
     * published for the same Repository and image path, so a published Manifest
     * never dangles: an image descriptor must resolve as a published Blob and an
     * index descriptor must resolve as a published child Manifest. A declared
     * descriptor size must match stored content length, and a child Manifest's media
     * type must match its persisted representation when available. Visibility is
     * resolved through the published references, never through a separate index,
     * and the check runs before any content is stored or published: a rejected
     * Manifest leaves no trace.
     *
     * @return a {@code Mono} completing empty when every descriptor resolves, and
     *         erroring with {@link RegistryV2InvalidManifestException} otherwise
     */
    private Mono<Void> requirePublishedDescriptors(String repositoryId, String imagePath,
            List<ManifestDescriptor> referencedBlobs, List<ManifestDescriptor> referencedManifests) {
        return Flux.fromIterable(referencedBlobs)
            .concatMap(descriptor -> requirePublishedDescriptor(repositoryId, imagePath, descriptor, "Blob",
                blobPath(imagePath, descriptor.digest().hex())))
            .thenMany(Flux.fromIterable(referencedManifests)
                .concatMap(descriptor -> requirePublishedDescriptor(repositoryId, imagePath, descriptor, "Manifest",
                    manifestPath(imagePath, "sha256:" + descriptor.digest().hex()))))
            .then();
    }

    private Mono<Void> requirePublishedDescriptor(String repositoryId, String imagePath,
            ManifestDescriptor descriptor, String kind, NativePath address) {
        String digest = "sha256:" + descriptor.digest().hex();
        return referenceStore.resolve(repositoryId, address)
            .switchIfEmpty(Mono.error(new RegistryV2InvalidManifestException(
                "Manifest references an unpublished " + kind + ": " + digest)))
            .flatMap(stored -> {
                Mono<Void> sizeCheck = descriptor.declaredSize()
                    .map(declared -> requireDeclaredSize(stored, declared, kind, digest))
                    .orElse(Mono.empty());
                if (!kind.equals("Manifest")) {
                    return sizeCheck;
                }
                return sizeCheck.then(requireDeclaredMediaType(repositoryId, imagePath, stored,
                    descriptor.mediaType(), digest));
            })
            .then();
    }

    private Mono<Void> requireDeclaredMediaType(String repositoryId, String imagePath, Digest stored,
            String declared, String digest) {
        return referenceStore.resolve(repositoryId, manifestTypePath(imagePath, stored))
            .flatMap(typeDigest -> blobStore.read(typeDigest)
                .switchIfEmpty(Mono.error(new IllegalStateException("Published Manifest media type is missing")))
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8))
                .flatMap(actual -> actual.equals(declared) ? Mono.<Void>empty()
                    : Mono.error(new RegistryV2InvalidManifestException("Manifest declares a child Manifest media type of "
                        + declared + " for " + digest + ", but the stored media type is " + actual))))
            .then();
    }

    /**
     * A descriptor that declares a size must declare the stored content length:
     * a client that fetched the declared bytes would otherwise receive a body of
     * a different length than the Manifest announced.
     */
    private Mono<Void> requireDeclaredSize(Digest stored, long declared, String kind, String digest) {
        return blobStore.size(stored)
            .switchIfEmpty(Mono.error(new RegistryV2InvalidManifestException(
                "Manifest references an unpublished " + kind + ": " + digest)))
            .flatMap(size -> size == declared ? Mono.<Void>empty()
                : Mono.error(new RegistryV2InvalidManifestException("Manifest declares a " + kind
                    + " size of " + declared + " for " + digest + ", but the stored content is "
                    + size + " bytes")));
    }

    /** Request-scoped response projection; its body is passed to the transport without copying. */
    public record ManifestReadResult(Digest digest, String mediaType, byte[] bytes) { }

    /**
     * Removes the Manifest reference addressed by ref for the given repository and
     * image path. Stored content is content-addressed and is never garbage
     * collected here: only the addressed reference is removed, so any other
     * reference that still binds the same Digest keeps serving that Manifest.
     * Removing a Tag address therefore leaves the Digest address readable, and
     * removing a Digest address leaves the stored media-type record and any Tag
     * bindings untouched (no cascade).
     *
     * @param repositoryId the repository id
     * @param imagePath    the image path within the repository
     * @param ref          the Manifest ref (Tag or Digest address) to remove
     * @return a {@code Mono} resolving to {@code true} when the reference existed
     *         and was removed, and {@code false} when it was absent (0..1)
     */
    public Mono<Boolean> deleteManifest(String repositoryId, String imagePath, String ref) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.remove(repositoryId, manifestPath(imagePath, ref));
        });
    }

    /**
     * Removes the Blob reference addressed by digest for the given repository and
     * image path. Blob content is immutable and content-addressed (ADR 002) and is
     * never reclaimed here: only the addressed reference is removed, so any other
     * Repository or image scope that published the same Digest keeps serving the
     * same bytes.
     *
     * @param repositoryId the repository id
     * @param imagePath    the image path within the repository
     * @param digest       the Blob Digest address to remove
     * @return a {@code Mono} resolving to {@code true} when the reference existed
     *         and was removed, and {@code false} when it was absent (0..1)
     */
    public Mono<Boolean> deleteBlob(String repositoryId, String imagePath, String digest) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.remove(repositoryId, blobPath(imagePath, hexOf(digest)));
        });
    }

    public Mono<ManifestReadResult> readManifestWithMetadata(String repositoryId, String imagePath,
            String ref, long maximumSize) {
        if (maximumSize < 0) {
            return Mono.error(new IllegalArgumentException("manifest document bound must not be negative"));
        }
        return manifestDigest(repositoryId, imagePath, ref)
            .flatMap(digest -> blobStore.size(digest)
                .flatMap(size -> {
                    if (size > maximumSize) {
                        return Mono.error(new RegistryV2ManifestTooLargeException(size, maximumSize));
                    }
                    return blobStore.read(digest)
                        .flatMap(bytes -> referenceStore.resolve(repositoryId, manifestTypePath(imagePath, digest))
                            .flatMap(typeDigest -> blobStore.read(typeDigest)
                                .switchIfEmpty(Mono.error(new IllegalStateException(
                                    "Published Manifest media type is missing"))))
                            .map(typeBytes -> new String(typeBytes, StandardCharsets.UTF_8))
                            // Legacy references did not persist a media type and defaulted to JSON.
                            .defaultIfEmpty("application/json")
                            .map(mediaType -> new ManifestReadResult(digest, mediaType, bytes)));
                }));
    }

    private NativePath manifestTypePath(String imagePath, Digest digest) {
        return nativePath(imagePath, "manifest-media-types", digest.hex());
    }

    /**
     * Reads the manifest document addressed by ref.
     *
     * @return a {@code Mono} resolving to the manifest bytes, or completing empty
     *         (0..1) when the manifest is absent
     */
    public Mono<byte[]> readManifest(String repositoryId, String imagePath, String ref) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, manifestPath(imagePath, ref))
                .flatMap(blobStore::read);
        });
    }

    /**
     * Reports whether a manifest addressed by ref exists.
     *
     * @return a {@code Mono} resolving to {@code true} when the manifest exists (0..1)
     */
    public Mono<Boolean> manifestExists(String repositoryId, String imagePath, String ref) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, manifestPath(imagePath, ref))
                .map(ignored -> true)
                .defaultIfEmpty(false);
        });
    }

    /**
     * Resolves the manifest ref to its content digest.
     *
     * @return a {@code Mono} resolving to the manifest digest, or completing empty
     *         (0..1) when the manifest is absent
     */
    public Mono<Digest> manifestDigest(String repositoryId, String imagePath, String ref) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return referenceStore.resolve(repositoryId, manifestPath(imagePath, ref));
        });
    }

    /** Bounded protocol page projection; no independent in-memory tag visibility. */
    public record TagPage(List<String> tags, boolean hasMore) {
        public TagPage {
            tags = List.copyOf(tags);
        }
    }

    public Mono<TagPage> listTagPage(String repositoryId, String imagePath, int size, String after) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            if (size < 1 || size > 1000) {
                return Mono.error(new IllegalArgumentException("Tag page size must be between 1 and 1000"));
            }
            return referenceStore.listNames(repositoryId, nativePath(imagePath, "manifests"), after,
                    size + 1, name -> !name.contains(":"))
                .map(names -> new TagPage(names.subList(0, Math.min(size, names.size())), names.size() > size));
        });
    }

    private void requireHosted(String repositoryId) {
        Repository repository = registry.find(repositoryId)
            .orElseThrow(() -> new RepositoryNotFoundException(repositoryId));
        if (!(repository.kind() instanceof RepositoryKind.Hosted)) {
            throw new UnsupportedRepositoryKindException(repositoryId, repository.kind());
        }
        if (!repository.protocol().apiCapabilities().contains(API_CAPABILITY)) {
            throw new UnsupportedRepositoryProtocolException(repositoryId, API_CAPABILITY);
        }
    }

    private NativePath blobPath(String imagePath, String digestHex) {
        return nativePath(imagePath, "blobs", digestHex);
    }

    private NativePath manifestPath(String imagePath, String ref) {
        return nativePath(imagePath, "manifests", ref);
    }

    private NativePath nativePath(String imagePath, String... tail) {
        List<String> segments = new ArrayList<>();
        segments.addAll(Arrays.asList(imagePath.split("/")));
        segments.addAll(Arrays.asList(tail));
        return new NativePath(segments);
    }

    private String hexOf(String digest) {
        int idx = digest.indexOf(':');
        if (idx < 0) {
            throw new IllegalArgumentException("digest must be of the form sha256:<hex>");
        }
        return digest.substring(idx + 1);
    }
}
