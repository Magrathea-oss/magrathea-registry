package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.ReferenceEntry;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Application use case for the content-addressed Registry V2 blob protocol
 * (REQ-CAS-V2), the common spec of the content-addressed macro-group.
 *
 * <p>This is the generic Registry V2 protocol (blob upload session, blob
 * download by digest, manifest store/read by ref, tag listing) implemented once
 * at the application level. It is technology-neutral: it never names a package
 * manager or container technology; the concrete repository and its protocol
 * suffixes are resolved through the mounted {@link RepositoryRegistry} and the
 * profile-carried {@link ProtocolBehavior}. Blobs are immutable and
 * digest-addressed; the Registry computes the Digest from the content and never
 * trusts a client-supplied one.</p>
 *
 * <p>Reactive cardinality is preserved: {@code Mono<T>} for 0..1 and {@code
 * Flux<T>} for 0..N. No {@code block()}/{@code subscribe()} appears in any
 * request chain; the runtime boundary subscribes. No domain rules live here —
 * this is application orchestration over the application ports.</p>
 */
public final class RegistryV2Service {

    /** Protocol version advertised by the Registry V2 API version check. */
    public static final String API_VERSION = "registry/2.0";

    private final RepositoryRegistry registry;
    private final BlobStore blobStore;
    private final ReferenceStore referenceStore;
    private final DigestCalculator digestCalculator;
    private final RegistryV2UploadSessionStore sessionStore;
    private final Map<String, Set<String>> tags = new ConcurrentHashMap<>();

    public RegistryV2Service(RepositoryRegistry registry, BlobStore blobStore,
            ReferenceStore referenceStore, DigestCalculator digestCalculator,
            RegistryV2UploadSessionStore sessionStore) {
        this.registry = registry;
        this.blobStore = blobStore;
        this.referenceStore = referenceStore;
        this.digestCalculator = digestCalculator;
        this.sessionStore = sessionStore;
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
            return Mono.just(sessionStore.start(repositoryId, imagePath));
        });
    }

    /**
     * Appends a chunk to an upload session and returns the accumulated offset.
     *
     * @param uploadId the upload session id
     * @param chunk    the chunk bytes
     * @return a {@code Mono} resolving to the accumulated byte count (0..1)
     */
    public Mono<Integer> appendChunk(String uploadId, byte[] chunk) {
        return Mono.defer(() -> Mono.just(sessionStore.append(uploadId, chunk)));
    }

    /**
     * Commits an upload session: computes the Registry digest of the content,
     * verifies it against the client-supplied digest, and stores the immutable
     * Blob plus its reference.
     *
     * <p>Two upload flows are supported: the chunked POST/PATCH/PUT flow (the
     * accumulated session bytes are committed) and the single-PUT flow (the
     * client sends the full Blob body in the commit request, so {@code body} is
     * used when present and the session may be empty).</p>
     *
     * @param uploadId     the upload session id
     * @param clientDigest the client-supplied digest (e.g. {@code sha256:...})
     * @param body         the request body bytes (may be empty for the chunked flow)
     * @return a {@code Mono} resolving to the committed Blob digest (0..1);
     *         errors with {@link RegistryV2DigestMismatchException} on a mismatch
     */
    public Mono<RegistryV2UploadResult> commitUpload(String uploadId, String clientDigest, byte[] body) {
        return Mono.defer(() -> {
            RegistryV2UploadSessionStore.Session session = sessionStore.take(uploadId);
            byte[] bytes = (body != null && body.length > 0) ? body : session.bytes();
            return digestCalculator.compute(bytes)
                .flatMap(computed -> {
                    String expected = "sha256:" + computed.hex();
                    if (!expected.equals(clientDigest)) {
                        return Mono.error(new RegistryV2DigestMismatchException(expected, clientDigest));
                    }
                    NativePath blobPath = blobPath(session.imagePath(), computed.hex());
                    return blobStore.store(computed, bytes)
                        .then(referenceStore.publish(session.repositoryId(),
                            List.of(new ReferenceEntry(blobPath, computed))))
                        .thenReturn(new RegistryV2UploadResult(computed));
                });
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
     * @param repositoryId the mounted repository id
     * @param imagePath    the image path within the repository
     * @param ref          the manifest ref (tag or digest)
     * @param bytes        the manifest bytes
     * @return a {@code Mono} resolving to the manifest content digest (0..1)
     */
    public Mono<RegistryV2ManifestResult> putManifest(String repositoryId, String imagePath, String ref, byte[] bytes) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            return digestCalculator.compute(bytes)
                .flatMap(digest -> blobStore.store(digest, bytes)
                    .then(referenceStore.publish(repositoryId,
                        List.of(new ReferenceEntry(manifestPath(imagePath, ref), digest))))
                    .then(Mono.fromSupplier(() -> {
                        recordTag(repositoryId, imagePath, ref);
                        return new RegistryV2ManifestResult(digest);
                    })));
        });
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

    /**
     * Lists the tags recorded for the image path.
     *
     * @return a {@code Mono} resolving to the tag list (0..1)
     */
    public Mono<List<String>> listTags(String repositoryId, String imagePath) {
        return Mono.defer(() -> {
            requireHosted(repositoryId);
            Set<String> set = tags.get(key(repositoryId, imagePath));
            List<String> result = set == null ? List.of() : new ArrayList<>(set);
            return Mono.just(result);
        });
    }

    private void recordTag(String repositoryId, String imagePath, String ref) {
        if (ref.startsWith("sha256:")) {
            return; // a digest ref is not a tag
        }
        tags.computeIfAbsent(key(repositoryId, imagePath), k -> ConcurrentHashMap.newKeySet()).add(ref);
    }

    private String key(String repositoryId, String imagePath) {
        return repositoryId + "/" + imagePath;
    }

    private void requireHosted(String repositoryId) {
        Repository repository = registry.find(repositoryId)
            .orElseThrow(() -> new RepositoryNotFoundException(repositoryId));
        if (!(repository.kind() instanceof RepositoryKind.Hosted)) {
            throw new UnsupportedRepositoryKindException(repositoryId, repository.kind());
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
