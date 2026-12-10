package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.ArtifactTooLargeException;
import dev.magrathea.registry.application.RegistryV2DigestMismatchException;
import dev.magrathea.registry.application.RegistryV2InvalidManifestException;
import dev.magrathea.registry.application.RegistryV2ManifestTooLargeException;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.UnsupportedRepositoryKindException;
import dev.magrathea.registry.application.UnsupportedRepositoryProtocolException;
import dev.magrathea.registry.application.ManifestDescriptor;
import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.ReferenceExistsException;
import dev.magrathea.registry.application.RegistryV2Service;
import dev.magrathea.registry.application.RegistryV2UploadSessionStore.UploadUnknownException;
import dev.magrathea.registry.application.RegistryV2UploadSessionStore.UploadBusyException;
import dev.magrathea.registry.application.RegistryV2UploadSessionStore.UploadRangeException;
import dev.magrathea.registry.application.RegistryV2UploadSessionStore.ChunkRange;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

@RestController
public final class RegistryV2Controller {

    private static final String DISTRIBUTION_API_VERSION_HEADER = "Docker-Distribution-Api-Version";
    private static final String CONTENT_DIGEST_HEADER = "Docker-Content-Digest";
    private static final String LOCATION_HEADER = "Location";
    private static final String RANGE_HEADER = "Range";
    private static final String UPLOAD_UUID_HEADER = "Docker-Upload-UUID";
    private static final ObjectMapper MANIFEST_DOCUMENTS = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final RegistryV2Service service;
    private final long maxManifestSize;

    public RegistryV2Controller(RegistryV2Service service, long maxManifestSize) {
        if (maxManifestSize < 0 || maxManifestSize > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("manifest document bound must be between 0 and Integer.MAX_VALUE");
        }
        this.service = service;
        this.maxManifestSize = maxManifestSize;
    }

    @GetMapping(value = {"/v2", "/v2/"})
    public Mono<ResponseEntity<Void>> apiVersion() {
        return service.apiVersion()
            .map(version -> ResponseEntity.ok()
                .header(DISTRIBUTION_API_VERSION_HEADER, version)
                .build());
    }

    @GetMapping("/v2/{*path}")
    public Mono<ResponseEntity<Flux<DataBuffer>>> get(@PathVariable String path,
            @RequestHeader(value = "Accept", required = false) String accept,
            @RequestHeader(value = "Range", required = false) String range,
            @RequestParam(value = "n", defaultValue = "100") int pageSize,
            @RequestParam(value = "last", defaultValue = "") String last) {
        return Mono.defer(() -> {
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            normalized = normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
            if (normalized.equals("_catalog")) {
                return service.catalogPage(pageSize, last)
                    .map(page -> document(HttpStatus.OK, new CatalogResponse(page.repositories()),
                        continuationHeaders("/v2/_catalog", pageSize, page.hasMore(),
                            () -> page.repositories().getLast())));
            }
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 2 && tail.get(0).equals("blobs")) {
                return service.blobMetadata(parsed.repositoryId(), parsed.imagePath(), tail.get(1))
                    .map(stored -> blobContent(stored, range))
                    .defaultIfEmpty(empty(HttpStatus.NOT_FOUND));
            }
            if (tail.size() == 2 && tail.get(0).equals("manifests")) {
                return service.readManifestWithMetadata(parsed.repositoryId(), parsed.imagePath(), tail.get(1),
                        maxManifestSize)
                    .map(result -> manifestGet(result, accept))
                    .defaultIfEmpty(empty(HttpStatus.NOT_FOUND))
                    .onErrorResume(RegistryV2ManifestTooLargeException.class,
                        failure -> Mono.just(error(HttpStatus.PAYLOAD_TOO_LARGE,
                            new StoreError("PAYLOAD_TOO_LARGE", failure.getMessage()))));
            }
            if (tail.size() == 3 && tail.get(0).equals("blobs") && tail.get(1).equals("uploads")) {
                return service.uploadOffset(parsed.repositoryId(), parsed.imagePath(), tail.get(2))
                    .map(offset -> {
                        HttpHeaders headers = new HttpHeaders();
                        headers.set(UPLOAD_UUID_HEADER, tail.get(2));
                        headers.set(RANGE_HEADER, "0-" + Math.max(0, offset - 1));
                        headers.set(LOCATION_HEADER, "/v2/" + parsed.name() + "/blobs/uploads/" + tail.get(2));
                        return new ResponseEntity<Flux<DataBuffer>>(Flux.empty(), headers, HttpStatus.NO_CONTENT);
                    });
            }
            if (tail.size() == 2 && tail.get(0).equals("tags") && tail.get(1).equals("list")) {
                return service.listTagPage(parsed.repositoryId(), parsed.imagePath(), pageSize, last)
                    .map(page -> document(HttpStatus.OK, new TagListResponse(parsed.name(), page.tags()),
                        continuationHeaders("/v2/" + parsed.name() + "/tags/list", pageSize,
                            page.hasMore(), () -> page.tags().getLast())));
            }
            return Mono.just(empty(HttpStatus.NOT_FOUND));
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(error(HttpStatus.BAD_REQUEST, new StoreError("INVALID_PATH", e.getMessage()))));
    }

    /**
     * Streams the stored Blob, or answers {@code 416} when the requested range lies
     * outside the stored content. The {@code Docker-Content-Digest} of the stored
     * Blob is reported for the whole body and for a partial body alike, so a client
     * can resume a download and still verify the content it was promised.
     */
    private ResponseEntity<Flux<DataBuffer>> blobContent(RegistryV2Service.BlobMetadata stored, String range) {
        ByteRange requested = ByteRange.of(range, stored.size());
        if (ByteRange.Outcome.UNSATISFIABLE == requested.outcome()) {
            return notSatisfiable(requested.unqualifiedTotal());
        }
        boolean partial = ByteRange.Outcome.PARTIAL == requested.outcome();
        long offset = partial ? requested.start() : 0L;
        long length = partial ? requested.length() : stored.size();
        HttpHeaders headers = new HttpHeaders();
        headers.set(CONTENT_DIGEST_HEADER, "sha256:" + stored.digest().hex());
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        headers.setContentLength(length);
        if (partial) {
            headers.set("Content-Range", requested.contentRange());
        }
        Flux<DataBuffer> body = service.readBlobStream(stored.digest(), offset, length)
            .map(RegistryV2Controller::wrap);
        return new ResponseEntity<Flux<DataBuffer>>(body, headers,
            partial ? HttpStatus.PARTIAL_CONTENT : HttpStatus.OK);
    }

    private ResponseEntity<Flux<DataBuffer>> notSatisfiable(String contentRange) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Content-Range", contentRange);
        return new ResponseEntity<Flux<DataBuffer>>(Flux.empty(), headers,
            HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
    }

    /** A response of the declared buffer stream that carries no body. */
    private ResponseEntity<Flux<DataBuffer>> empty(HttpStatus status) {
        return new ResponseEntity<Flux<DataBuffer>>(Flux.empty(), status);
    }

    /**
     * Renders a protocol document as JSON bytes in one buffer: the declared body type
     * of this route is a buffer stream, so a document is written as bytes rather than
     * as an object the message writers could not encode.
     */
    private ResponseEntity<Flux<DataBuffer>> document(HttpStatus status, Object payload, HttpHeaders headers) {
        byte[] body = jsonBytes(payload);
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setContentLength(body.length);
        return new ResponseEntity<Flux<DataBuffer>>(Flux.just(wrap(body)), headers, status);
    }

    private ResponseEntity<Flux<DataBuffer>> error(HttpStatus status, StoreError error) {
        return document(status, error, new HttpHeaders());
    }

    private byte[] jsonBytes(Object payload) {
        try {
            return MANIFEST_DOCUMENTS.writeValueAsBytes(payload);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("unable to render the response document " + payload, failure);
        }
    }

    /**
     * The bounded continuation header of a paged listing, when one exists. The last
     * key is read only for a page that has more, because an exhausted listing has no
     * last element to name.
     */
    private HttpHeaders continuationHeaders(String base, int pageSize, boolean hasMore,
            java.util.function.Supplier<String> last) {
        HttpHeaders headers = new HttpHeaders();
        if (!hasMore) {
            return headers;
        }
        String next = org.springframework.web.util.UriComponentsBuilder.fromPath(base)
            .queryParam("n", pageSize).queryParam("last", last.get()).build().encode().toUriString();
        headers.set("Link", "<" + next + ">; rel=\"next\"");
        return headers;
    }

    private static DataBuffer wrap(byte[] content) {
        return DefaultDataBufferFactory.sharedInstance.wrap(content);
    }

    private static DataBuffer wrap(ByteBuffer content) {
        return DefaultDataBufferFactory.sharedInstance.wrap(content);
    }

    @PostMapping("/v2/{*path}")
    public Mono<ResponseEntity<Object>> post(@PathVariable String path,
            @RequestParam(value = "mount", required = false) String mount,
            @RequestParam(value = "from", required = false) String from) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 2 && tail.get(0).equals("blobs") && tail.get(1).equals("uploads")) {
                // The session is only started when subscribed, so a successful
                // mount never creates one.
                Mono<ResponseEntity<Object>> started = service.startUpload(parsed.repositoryId(), parsed.imagePath())
                    .map(uploadId -> ResponseEntity.status(HttpStatus.ACCEPTED)
                        .header(LOCATION_HEADER, "/v2/" + parsed.name() + "/blobs/uploads/" + uploadId)
                        .header(UPLOAD_UUID_HEADER, uploadId)
                        .header(RANGE_HEADER, "0-0")
                        .<Object>build());
                if (mount == null || from == null) {
                    return started;
                }
                DockerName source = nameOf(from);
                return service.mountBlob(parsed.repositoryId(), parsed.imagePath(), mount,
                        source.repositoryId(), source.imagePath())
                    .map(result -> ResponseEntity.status(HttpStatus.CREATED)
                        .header(CONTENT_DIGEST_HEADER, "sha256:" + result.digest().hex())
                        .header(LOCATION_HEADER, "/v2/" + parsed.name() + "/blobs/sha256:" + result.digest().hex())
                        .<Object>build())
                    .switchIfEmpty(Mono.defer(() -> started));
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    @PatchMapping("/v2/{*path}")
    public Mono<ResponseEntity<Object>> patch(@PathVariable String path,
            @RequestBody(required = false) Flux<DataBuffer> body,
            @RequestHeader(value = "Content-Range", required = false) String contentRange) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 3 && tail.get(0).equals("blobs") && tail.get(1).equals("uploads")) {
                Flux<ByteBuffer> chunk = body == null ? Flux.empty()
                    : body.map(RegistryV2Controller::copyOf);
                return service.appendChunk(parsed.repositoryId(), parsed.imagePath(), tail.get(2), chunk,
                    chunkRange(contentRange))
                    .map(offset -> ResponseEntity.status(HttpStatus.ACCEPTED)
                        .header(RANGE_HEADER, "0-" + Math.max(0, offset - 1))
                        .header(UPLOAD_UUID_HEADER, tail.get(2))
                        .header(LOCATION_HEADER, "/v2/" + parsed.name() + "/blobs/uploads/" + tail.get(2))
                        .<Object>build())
                    .onErrorResume(UploadRangeException.class,
                        failure -> Mono.just(invalidRange(failure, parsed)))
                    .onErrorResume(ArtifactTooLargeException.class,
                        breach -> Mono.just(payloadTooLarge(breach)));
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    @PutMapping("/v2/{*path}")
    public Mono<ResponseEntity<Object>> put(@PathVariable String path,
            @RequestBody(required = false) Flux<DataBuffer> body,
            @RequestParam(required = false) String digest,
            @RequestHeader(value = "Content-Type", defaultValue = MediaType.APPLICATION_JSON_VALUE) String contentType,
            @RequestHeader(value = "Content-Range", required = false) String contentRange,
            @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 3 && tail.get(0).equals("blobs") && tail.get(1).equals("uploads")) {
                Flux<ByteBuffer> content = body == null
                    ? Flux.empty() : body.map(RegistryV2Controller::copyOf);
                return service.commitUpload(parsed.repositoryId(), parsed.imagePath(), tail.get(2), digest,
                    content, chunkRange(contentRange))
                    .map(result -> ResponseEntity.status(HttpStatus.CREATED)
                        .header(CONTENT_DIGEST_HEADER, "sha256:" + result.digest().hex())
                        .header(LOCATION_HEADER, "/v2/" + parsed.name() + "/blobs/sha256:" + result.digest().hex())
                        .<Object>build())
                    .onErrorResume(UploadRangeException.class,
                        failure -> Mono.just(invalidRange(failure, parsed)))
                    .onErrorResume(ArtifactTooLargeException.class,
                        breach -> Mono.just(payloadTooLarge(breach)));
            }
            if (tail.size() == 2 && tail.get(0).equals("manifests")) {
                return boundedDocument(body == null ? Flux.empty() : body, maxManifestSize)
                    .flatMap(manifestBytes -> {
                    ManifestReferences references = manifestReferences(manifestBytes);
                    return service.putManifest(parsed.repositoryId(), parsed.imagePath(), tail.get(1),
                        MediaType.parseMediaType(contentType).toString(), manifestBytes, expectedRevision(ifMatch),
                        references.blobs(), references.children())
                        .map(result -> ResponseEntity.status(HttpStatus.CREATED)
                            .header(CONTENT_DIGEST_HEADER, "sha256:" + result.digest().hex())
                            .header(LOCATION_HEADER,
                                "/v2/" + parsed.name() + "/manifests/sha256:" + result.digest().hex())
                            .build());
                });
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(DocumentTooLarge.class,
            breach -> Mono.just(documentTooLarge(breach))
        ).onErrorResume(RegistryV2DigestMismatchException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new ProtocolErrors(List.of(new ProtocolError("DIGEST_INVALID", e.getMessage())))))
        ).onErrorResume(RegistryV2InvalidManifestException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new ProtocolErrors(List.of(new ProtocolError("MANIFEST_INVALID", e.getMessage())))))
        ).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    /**
     * Copies one request buffer to heap memory and releases the pooled original, so the
     * application port receives a technology-neutral byte buffer it may hold while the
     * content is staged on disk.
     */
    private static ByteBuffer copyOf(DataBuffer buffer) {
        ByteBuffer view = buffer.toByteBuffer();
        ByteBuffer copy = ByteBuffer.allocate(view.remaining());
        copy.put(view);
        copy.flip();
        DataBufferUtils.release(buffer);
        return copy;
    }

    /**
     * Materializes the bounded Manifest document this protocol validates as a whole.
     * Spring's bounded join owns every pooled request buffer, including the emission
     * that crosses the limit and the queued buffers discarded on cancellation, so the
     * adapter must not release that crossing emission separately. Blob bodies on the
     * same route remain streamed.
     */
    private static Mono<byte[]> boundedDocument(Flux<DataBuffer> body, long bound) {
        if (bound < 0 || bound > Integer.MAX_VALUE) {
            return Mono.error(new IllegalArgumentException(
                "manifest document bound must be between 0 and " + Integer.MAX_VALUE + " bytes"));
        }
        return Mono.defer(() -> {
            AtomicLong arrived = new AtomicLong();
            return DataBufferUtils.join(
                    body.doOnNext(buffer -> arrived.addAndGet(buffer.readableByteCount())),
                    (int) bound)
                .map(buffer -> {
                    try {
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return bytes;
                    } finally {
                        DataBufferUtils.release(buffer);
                    }
                })
                .defaultIfEmpty(new byte[0])
                .onErrorMap(DataBufferLimitException.class,
                    ignored -> new DocumentTooLarge(arrived.get(), bound));
        });
    }

    /**
     * Rejected request document beyond the declared Manifest document bound. The
     * rejection publishes nothing: the document was never aggregated, validated or
     * stored, and the Upload Session routes are unaffected by this bound.
     */
    private static final class DocumentTooLarge extends RuntimeException {

        private DocumentTooLarge(long size, long bound) {
            super("manifest document of " + size + " bytes exceeds the declared manifest "
                + "document bound of " + bound + " bytes");
        }
    }

    /**
     * Renders a rejected request document as the Registry's own typed error, so the
     * client sees the same capacity contract as the upload routes rather than a
     * framework error document.
     */
    private ResponseEntity<Object> documentTooLarge(DocumentTooLarge breach) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
            .body((Object) new StoreError("PAYLOAD_TOO_LARGE", breach.getMessage()));
    }

    @DeleteMapping("/v2/{*path}")
    public Mono<ResponseEntity<Object>> delete(@PathVariable String path) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 3 && tail.get(0).equals("blobs") && tail.get(1).equals("uploads")) {
                return service.cancelUpload(parsed.repositoryId(), parsed.imagePath(), tail.get(2))
                    .thenReturn(ResponseEntity.noContent().build());
            }
            if (tail.size() == 2 && tail.get(0).equals("manifests")) {
                return service.deleteManifest(parsed.repositoryId(), parsed.imagePath(), tail.get(1))
                    .map(removed -> removed
                        ? ResponseEntity.status(HttpStatus.ACCEPTED).<Object>build()
                        : ResponseEntity.status(HttpStatus.NOT_FOUND).<Object>body(
                            new ProtocolErrors(List.of(new ProtocolError("MANIFEST_UNKNOWN",
                                "Manifest '" + tail.get(1) + "' is not published")))));
            }
            if (tail.size() == 2 && tail.get(0).equals("blobs")) {
                return service.deleteBlob(parsed.repositoryId(), parsed.imagePath(), tail.get(1))
                    .map(removed -> removed
                        ? ResponseEntity.status(HttpStatus.ACCEPTED).<Object>build()
                        : ResponseEntity.status(HttpStatus.NOT_FOUND).<Object>body(
                            new ProtocolErrors(List.of(new ProtocolError("BLOB_UNKNOWN",
                                "Blob '" + tail.get(1) + "' is not published")))));
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    @RequestMapping(method = RequestMethod.HEAD, path = "/v2/{*path}")
    public Mono<ResponseEntity<Object>> head(@PathVariable String path,
            @RequestHeader(value = "Accept", required = false) String accept) {
        return Mono.defer(() -> {
            NameAndTail parsed = parse(path);
            List<String> tail = parsed.tail();
            if (tail.size() == 2 && tail.get(0).equals("blobs")) {
                return service.blobMetadata(parsed.repositoryId(), parsed.imagePath(), tail.get(1))
                    .map(metadata -> ResponseEntity.ok()
                        .header(CONTENT_DIGEST_HEADER, "sha256:" + metadata.digest().hex())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .contentLength(metadata.size())
                        .build())
                    .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
            }
            if (tail.size() == 2 && tail.get(0).equals("manifests")) {
                return service.readManifestWithMetadata(parsed.repositoryId(), parsed.imagePath(), tail.get(1),
                        maxManifestSize)
                    .map(result -> manifestHead(result, accept))
                    .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build())
                    .onErrorResume(RegistryV2ManifestTooLargeException.class, failure -> Mono.just(
                        ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                            .<Object>body(new StoreError("PAYLOAD_TOO_LARGE", failure.getMessage()))));
            }
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(UploadUnknownException.class)
    public ResponseEntity<ProtocolErrors> unknownUpload(UploadUnknownException failure) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
            .body(new ProtocolErrors(List.of(new ProtocolError("BLOB_UPLOAD_UNKNOWN", failure.getMessage()))));
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(UploadBusyException.class)
    public ResponseEntity<ProtocolErrors> busyUpload(UploadBusyException failure) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new ProtocolErrors(List.of(new ProtocolError("BLOB_UPLOAD_INVALID", failure.getMessage()))));
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(ReferenceExistsException.class)
    public ResponseEntity<ProtocolErrors> staleManifest(ReferenceExistsException failure) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new ProtocolErrors(List.of(new ProtocolError("MANIFEST_INVALID", failure.getMessage()))));
    }

    @org.springframework.web.bind.annotation.ExceptionHandler({
        RepositoryNotFoundException.class, UnsupportedRepositoryKindException.class,
        UnsupportedRepositoryProtocolException.class
    })
    public ResponseEntity<ProtocolErrors> unknownRepository(RuntimeException failure) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
            .body(new ProtocolErrors(List.of(new ProtocolError(
                "NAME_UNKNOWN", "repository name not known to registry"))));
    }

    private ResponseEntity<Object> invalidRange(UploadRangeException failure, NameAndTail parsed) {
        return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
            .header(UPLOAD_UUID_HEADER, parsed.tail().get(2))
            .header(LOCATION_HEADER, "/v2/" + parsed.name() + "/blobs/uploads/" + parsed.tail().get(2))
            .header(RANGE_HEADER, "0-" + Math.max(0, failure.offset() - 1))
            .body(new ProtocolErrors(List.of(new ProtocolError("BLOB_UPLOAD_INVALID", failure.getMessage()))));
    }

    /**
     * Rejects an Upload Session body that crossed the declared upload capacity. The
     * use case already discarded the session, so no content reached the store.
     */
    private ResponseEntity<Object> payloadTooLarge(ArtifactTooLargeException breach) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
            .body((Object) new StoreError("PAYLOAD_TOO_LARGE", breach.getMessage()));
    }

    private ChunkRange chunkRange(String value) {
        if (value == null) {
            return ChunkRange.Unspecified.INSTANCE;
        }
        if (!value.matches("[0-9]+-[0-9]+")) {
            return ChunkRange.Malformed.INSTANCE;
        }
        String[] bounds = value.split("-", 2);
        try {
            return new ChunkRange.Inclusive(Long.parseLong(bounds[0]), Long.parseLong(bounds[1]));
        } catch (NumberFormatException overflow) {
            // Owner-scoped application validation decides whether an offset may be disclosed.
            return ChunkRange.Malformed.INSTANCE;
        }
    }

    private Optional<Digest> expectedRevision(String ifMatch) {
        if (ifMatch == null) {
            return Optional.empty();
        }
        if (!ifMatch.matches("\"sha256:[0-9a-f]{64}\"")) {
            throw new IllegalArgumentException("If-Match must contain one strong sha256 ETag");
        }
        return Optional.of(new Digest(ifMatch.substring(8, ifMatch.length() - 1)));
    }

    /**
     * Extracts the descriptors a Manifest document declares: image descriptors
     * ({@code config} and {@code layers}) address Blobs, and index descriptors
     * ({@code manifests}) address child Manifests. This is OCI document-shape
     * extraction at the inbound wire boundary, exactly like the media type and
     * {@code If-Match} parsing above; whether those addresses are published is
     * decided by the application, never here.
     *
     * <p>A document that is not valid JSON, or that carries a malformed descriptor
     * Digest, is rejected as an invalid Manifest.</p>
     */
    private ManifestReferences manifestReferences(byte[] manifestBytes) {
        if (manifestBytes.length == 0) {
            throw new RegistryV2InvalidManifestException("Manifest document is empty");
        }
        JsonNode document;
        try {
            document = MANIFEST_DOCUMENTS.readTree(manifestBytes);
        } catch (IOException malformed) {
            throw new RegistryV2InvalidManifestException("Manifest document is not valid JSON");
        }
        if (document == null || !document.isObject()
                || !document.path("schemaVersion").isIntegralNumber()
                || !document.path("schemaVersion").canConvertToInt()
                || document.path("schemaVersion").intValue() != 2
                || !document.path("mediaType").isTextual()
                || document.path("mediaType").asText().isBlank()) {
            throw new RegistryV2InvalidManifestException(
                "Manifest document must be an object with schemaVersion 2");
        }

        List<ManifestDescriptor> blobs = new ArrayList<>();
        List<ManifestDescriptor> children = new ArrayList<>();
        JsonNode config = document.get("config");
        JsonNode layers = document.get("layers");
        JsonNode manifests = document.get("manifests");
        if (config != null || layers != null) {
            if (config == null || !config.isObject() || layers == null || !layers.isArray() || manifests != null) {
                throw new RegistryV2InvalidManifestException(
                    "Image Manifest must declare a config descriptor and a layers array");
            }
            blobs.add(descriptor(config, "Blob"));
            for (JsonNode layer : layers) {
                blobs.add(descriptor(layer, "Blob"));
            }
        } else if (manifests != null) {
            if (!manifests.isArray()) {
                throw new RegistryV2InvalidManifestException("Image Index manifests must be an array");
            }
            for (JsonNode child : manifests) {
                children.add(descriptor(child, "Manifest"));
            }
        } else {
            throw new RegistryV2InvalidManifestException(
                "Manifest document must declare image descriptors or index manifests");
        }
        return new ManifestReferences(List.copyOf(blobs), List.copyOf(children));
    }

    private ManifestDescriptor descriptor(JsonNode node, String kind) {
        if (node == null || !node.isObject() || !node.path("mediaType").isTextual()
                || node.path("mediaType").asText().isBlank() || !node.path("digest").isTextual()
                || !node.path("size").isIntegralNumber() || !node.path("size").canConvertToLong()
                || node.path("size").asLong() < 0) {
            throw new RegistryV2InvalidManifestException("Manifest contains an invalid " + kind + " descriptor");
        }
        Digest digest = descriptorDigest(node.path("digest").asText(), kind);
        String mediaType;
        try {
            mediaType = MediaType.parseMediaType(node.path("mediaType").asText()).toString();
        } catch (IllegalArgumentException malformed) {
            throw new RegistryV2InvalidManifestException(
                "Manifest contains an invalid " + kind + " descriptor media type");
        }
        return new ManifestDescriptor(digest, mediaType, Optional.of(node.path("size").asLong()));
    }

    private Digest descriptorDigest(String digest, String kind) {
        if (!digest.matches("sha256:[0-9a-f]{64}")) {
            throw new RegistryV2InvalidManifestException(
                "Manifest references a malformed " + kind + " digest: " + digest);
        }
        return new Digest(digest.substring("sha256:".length()));
    }

    /** Descriptors parsed from one Manifest document, grouped by the kind they address. */
    private record ManifestReferences(List<ManifestDescriptor> blobs, List<ManifestDescriptor> children) { }

    /** Immutable protocol error documents, without application state. */
    public record ProtocolError(String code, String message) { }
    public record ProtocolErrors(List<ProtocolError> errors) {
        public ProtocolErrors {
            errors = List.copyOf(errors);
        }
    }

    private ResponseEntity<Flux<DataBuffer>> manifestGet(RegistryV2Service.ManifestReadResult result, String accept) {
        if (!accepts(MediaType.parseMediaType(result.mediaType()), accept)) {
            return empty(HttpStatus.NOT_ACCEPTABLE);
        }
        return new ResponseEntity<Flux<DataBuffer>>(Flux.just(wrap(result.bytes())), manifestHeaders(result),
            HttpStatus.OK);
    }

    private ResponseEntity<Object> manifestHead(RegistryV2Service.ManifestReadResult result, String accept) {
        if (!accepts(MediaType.parseMediaType(result.mediaType()), accept)) {
            return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build();
        }
        return new ResponseEntity<>(manifestHeaders(result), HttpStatus.OK);
    }

    /**
     * The identity headers of a Manifest representation: the stored Digest, the
     * Digest as ETag, the negotiated media type and the stored content length. They
     * are reported for a {@code GET} body and a {@code HEAD} probe alike.
     */
    private HttpHeaders manifestHeaders(RegistryV2Service.ManifestReadResult result) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(CONTENT_DIGEST_HEADER, "sha256:" + result.digest().hex());
        headers.setETag("\"sha256:" + result.digest().hex() + "\"");
        headers.setContentType(MediaType.parseMediaType(result.mediaType()));
        headers.setContentLength(result.bytes().length);
        return headers;
    }

    /** HTTP representation negotiation, not protocol routing or application policy. */
    private boolean accepts(MediaType representation, String accept) {
        if (accept == null || accept.isBlank()) {
            return true;
        }
        int bestSpecificity = -1;
        double quality = 0;
        for (MediaType range : MediaType.parseMediaTypes(accept)) {
            if (!range.includes(representation)) {
                continue;
            }
            boolean parametersMatch = range.getParameters().entrySet().stream()
                .filter(parameter -> !parameter.getKey().equalsIgnoreCase("q"))
                .allMatch(parameter -> parameter.getValue().equals(representation.getParameter(parameter.getKey())));
            if (!parametersMatch) {
                continue;
            }
            int specificity = range.isWildcardType() ? 0 : range.getSubtype().equals("*") ? 1
                : range.isWildcardSubtype() ? 2 : 3;
            int parameterCount = (int) range.getParameters().keySet().stream()
                .filter(key -> !key.equalsIgnoreCase("q")).count();
            specificity = specificity * 1000 + parameterCount;
            if (specificity > bestSpecificity) {
                bestSpecificity = specificity;
                quality = range.getQualityValue();
            } else if (specificity == bestSpecificity) {
                quality = Math.max(quality, range.getQualityValue());
            }
        }
        return quality > 0;
    }

    /** A Docker name is a Repository id followed by the image path, as in the V2 path. */
    private DockerName nameOf(String dockerName) {
        List<String> segments = Arrays.stream(dockerName.split("/"))
            .filter(s -> !s.isBlank())
            .toList();
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("empty Docker name");
        }
        return new DockerName(segments.get(0), String.join("/", segments.subList(1, segments.size())));
    }

    private NameAndTail parse(String path) {
        List<String> segments = Arrays.stream(path.split("/"))
            .filter(s -> !s.isBlank())
            .toList();
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("empty Registry V2 path");
        }
        int tailLen;
        if (segments.size() >= 3 && segments.get(segments.size() - 3).equals("blobs")
                && segments.get(segments.size() - 2).equals("uploads")) {
            tailLen = 3;
        } else if (segments.size() >= 2 && segments.get(segments.size() - 2).equals("blobs")
                && segments.get(segments.size() - 1).equals("uploads")) {
            tailLen = 2;
        } else if (segments.size() >= 2 && segments.get(segments.size() - 2).equals("blobs")) {
            tailLen = 2;
        } else if (segments.size() >= 2 && segments.get(segments.size() - 2).equals("manifests")) {
            tailLen = 2;
        } else if (segments.size() >= 2 && segments.get(segments.size() - 2).equals("tags")
                && segments.get(segments.size() - 1).equals("list")) {
            tailLen = 2;
        } else {
            throw new IllegalArgumentException("unsupported Registry V2 path: " + path);
        }
        List<String> nameSegments = segments.subList(0, segments.size() - tailLen);
        if (nameSegments.isEmpty()) {
            throw new IllegalArgumentException("missing repository name in Registry V2 path");
        }
        String name = String.join("/", nameSegments);
        DockerName dockerName = nameOf(name);
        List<String> tail = segments.subList(segments.size() - tailLen, segments.size());
        return new NameAndTail(dockerName.repositoryId(), dockerName.imagePath(), name, tail);
    }

    private record NameAndTail(String repositoryId, String imagePath, String name, List<String> tail) { }

    private record DockerName(String repositoryId, String imagePath) { }

    private record TagListResponse(String name, List<String> tags) { }
    private record CatalogResponse(List<String> repositories) { }
}
