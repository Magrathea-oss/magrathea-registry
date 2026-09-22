package dev.magrathea.registry.api.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.magrathea.registry.application.ArtifactTooLargeException;
import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.PathKind;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.UnsupportedRepositoryKindException;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.ReferenceExistsException;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Inbound HTTP adapter for hosted artifact storage by Native Path (REQ-MVN-001).
 *
 * <p>Thin adapter following {@code extract -> delegate -> response}: it extracts
 * the repository id and Native Path from the URL, delegates storage/read to the
 * {@link HostedArtifactService} use case, and maps the outcome to an HTTP response.
 * It contains no domain rules and no repository logic. Path classification
 * (artifact vs Registry-owned checksum sidecar vs metadata) is delegated to the
 * profile-driven service, never hard-coded here.</p>
 *
 * <p>Reactive cardinality is preserved: both the publication body and the served
 * artifact body are streamed {@code Flux<DataBuffer>} (0..N) — the publication body is
 * handed to the use case as {@code Flux<ByteBuffer>} — the store/read results are
 * {@code Mono} (0..1), and no production chain blocks or subscribes. A missing document
 * completes empty and maps to 404.</p>
 *
 * <p>The publication body is read from the request as a stream rather than decoded
 * into a byte array, so the accepted content is bounded by the declared upload
 * capacity of the use case and not by the in-memory request body size the codec
 * would need: a publication above that capacity is rejected with {@code 413} and a
 * typed {@link StoreError} document, and it publishes nothing.</p>
 */
@RestController
public final class HostedArtifactController {

    private final HostedArtifactService service;
    private final ObjectMapper json;

    public HostedArtifactController(HostedArtifactService service, ObjectMapper json) {
        this.service = Objects.requireNonNull(service, "service");
        this.json = Objects.requireNonNull(json, "json");
    }

    /**
     * Stores the streamed request body as the artifact at the Native Path and returns
     * {@code 201} with the Registry-computed digest, sidecar, and metadata, or
     * {@code 403} when the client attempts to write a Registry-owned path
     * (checksum sidecar / metadata), {@code 404} when the repository is
     * unconfigured, {@code 409} on a duplicate/unsupported write, or {@code 413}
     * when the content exceeds the declared upload capacity.
     */
    @PutMapping("/repository/{repo}/{*path}")
    public Mono<ResponseEntity<Object>> putArtifact(
            @PathVariable String repo, @PathVariable String path,
            @RequestHeader(value = HttpHeaders.CONTENT_LENGTH, required = false) String contentLength,
            @RequestBody Flux<DataBuffer> body) {
        return Mono.defer(() -> {
            NativePath nativePath = parseNativePath(path);
            Flux<ByteBuffer> content = body.map(HostedArtifactController::copyOf);
            return service.isRegistryOwnedPath(repo, nativePath)
                .flatMap(owned -> {
                    if (owned) {
                        return Mono.just(ResponseEntity.status(HttpStatus.FORBIDDEN)
                            .body((Object) new StoreError("REGISTRY_OWNED_PATH",
                                "client PUT to a Registry-owned path is rejected")));
                    }
                    return service.storeStreamed(repo, nativePath, content, declaredLength(contentLength))
                        .map(result -> ResponseEntity.status(HttpStatus.CREATED)
                            .body((Object) new StoreResponse(
                                "sha256:" + result.digest().hex(), result.checksumSidecar(), result.metadata())))
                        .onErrorResume(ArtifactTooLargeException.class,
                            e -> Mono.just(ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                                .body((Object) new StoreError("PAYLOAD_TOO_LARGE", e.getMessage()))))
                        .onErrorResume(RepositoryNotFoundException.class,
                            e -> Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND)
                                .body((Object) new StoreError("REPOSITORY_NOT_FOUND", e.getMessage()))))
                        .onErrorResume(UnsupportedRepositoryKindException.class,
                            e -> Mono.just(ResponseEntity.status(HttpStatus.CONFLICT)
                                .body((Object) new StoreError("UNSUPPORTED_REPOSITORY_KIND", e.getMessage()))))
                        .onErrorResume(ReferenceExistsException.class,
                            e -> Mono.just(ResponseEntity.status(HttpStatus.CONFLICT)
                                .body((Object) new StoreError("REFERENCE_EXISTS", e.getMessage()))));
                });
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    /**
     * Returns the document addressed by the Native Path: the artifact bytes as a
     * chunked stream ({@code 200}, or {@code 206 Partial Content} with the exact
     * requested byte range), the Registry-computed checksum sidecar ({@code 200}), or
     * the deterministic A-level metadata ({@code 200}), or {@code 404} when the
     * repository is unconfigured or the document is absent.
     *
     * <p>The artifact body is declared as {@code Flux<DataBuffer>} and the stored Blob
     * is streamed in bounded chunks, so a published artifact is served without being
     * materialized as a byte array, and a {@code Range} request resumes a partially
     * transferred download. The checksum sidecar and the A-level metadata are small
     * documents and stay served in whole: a {@code Range} against them is ignored and
     * the whole document is returned.</p>
     *
     * <p>Content-Type routing is delegated to the profile-driven
     * {@code HostedArtifactService#classifyPath}; the adapter performs no
     * hard-coded suffix rules.</p>
     */
    @GetMapping("/repository/{repo}/{*path}")
    public Mono<ResponseEntity<Flux<DataBuffer>>> getArtifactOrDocument(
            @PathVariable String repo, @PathVariable String path,
            @RequestHeader(value = "Range", required = false) String range) {
        return Mono.defer(() -> {
            NativePath nativePath = parseNativePath(path);
            return service.classifyPath(repo, nativePath)
                .flatMap(kind -> switch (kind) {
                    case ABSENT_REPOSITORY -> Mono.just(notFound());
                    case CHECKSUM_SIDECAR -> document(repo, nativePath, MediaType.TEXT_PLAIN);
                    case METADATA -> document(repo, nativePath, MediaType.APPLICATION_JSON);
                    default -> artifact(repo, nativePath, range);
                });
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(invalidPath(e.getMessage())));
    }

    /**
     * Streams the artifact: the stored length and digest are resolved without loading
     * the content, the {@code Range} header is interpreted against that length, and the
     * requested span is streamed from the Blob store. An absent document completes
     * empty and maps to {@code 404}.
     */
    private Mono<ResponseEntity<Flux<DataBuffer>>> artifact(String repo, NativePath nativePath, String range) {
        return service.readStreamMetadata(repo, nativePath)
            .map(stored -> {
                ByteRange requested = ByteRange.of(range, stored.size());
                return switch (requested.outcome()) {
                    case PARTIAL -> streaming(repo, nativePath, requested.start(), requested.length(),
                        contentHeaders(requested.length(), requested.contentRange()),
                        HttpStatus.PARTIAL_CONTENT);
                    case UNSATISFIABLE -> notSatisfiable(requested.unqualifiedTotal());
                    case FULL -> streaming(repo, nativePath, 0L, stored.size(),
                        contentHeaders(stored.size(), null), HttpStatus.OK);
                };
            })
            .defaultIfEmpty(notFound());
    }

    /** Renders one small stored document as a whole-content response. */
    private Mono<ResponseEntity<Flux<DataBuffer>>> document(String repo, NativePath nativePath, MediaType mediaType) {
        return service.read(repo, nativePath)
            .map(bytes -> {
                HttpHeaders headers = contentHeaders(bytes.length, null);
                headers.setContentType(mediaType);
                return new ResponseEntity<Flux<DataBuffer>>(
                    Flux.just(wrap(bytes)), headers, HttpStatus.OK);
            })
            .defaultIfEmpty(notFound());
    }

    private ResponseEntity<Flux<DataBuffer>> streaming(String repo, NativePath nativePath, long offset, long length,
            HttpHeaders headers, HttpStatus status) {
        Flux<DataBuffer> body = service.readStream(repo, nativePath, offset, length)
            .map(HostedArtifactController::wrap);
        return new ResponseEntity<Flux<DataBuffer>>(body, headers, status);
    }

    private HttpHeaders contentHeaders(long contentLength, String contentRange) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentLength(contentLength);
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        if (contentRange != null) {
            headers.set("Content-Range", contentRange);
        }
        return headers;
    }

    private ResponseEntity<Flux<DataBuffer>> notSatisfiable(String contentRange) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Content-Range", contentRange);
        return new ResponseEntity<Flux<DataBuffer>>(Flux.empty(), headers,
            HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
    }

    private ResponseEntity<Flux<DataBuffer>> notFound() {
        return new ResponseEntity<Flux<DataBuffer>>(Flux.empty(), HttpStatus.NOT_FOUND);
    }

    private ResponseEntity<Flux<DataBuffer>> invalidPath(String message) {
        return error(HttpStatus.BAD_REQUEST, new StoreError("INVALID_PATH", message));
    }

    /**
     * Renders a typed error document for a response whose body type is the streamed
     * content, the same way the distribution mirror route does: the declared body type
     * of a streaming route is a buffer stream, so an error document is written as JSON
     * bytes wrapped in a single buffer rather than as an object the message writers
     * could not encode.
     */
    private ResponseEntity<Flux<DataBuffer>> error(HttpStatus status, StoreError error) {
        byte[] payload = errorDocument(error);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setContentLength(payload.length);
        return new ResponseEntity<Flux<DataBuffer>>(Flux.just(wrap(payload)), headers, status);
    }

    private byte[] errorDocument(StoreError error) {
        try {
            return json.writeValueAsBytes(error);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("unable to render the error document " + error.error(), failure);
        }
    }

    /**
     * Wraps content in a single response buffer. The small documents of this route are
     * whole documents by construction, and a streamed chunk arrives as a byte buffer,
     * so both become one buffer emission of the declared stream.
     */
    private static DataBuffer wrap(byte[] content) {
        return DefaultDataBufferFactory.sharedInstance.wrap(content);
    }

    private static DataBuffer wrap(ByteBuffer content) {
        return DefaultDataBufferFactory.sharedInstance.wrap(content);
    }


    /**
     * The request content as a stream of byte buffers. The buffers are copied into
     * heap buffers of the same bounded size and released, so no pooled request memory
     * is retained past an emission, and the use case never sees a Spring type.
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
     * The content length the client declared, or a negative value when it declared
     * none or named it unparseably, so the use case enforces the capacity against the
     * streamed bytes instead.
     */
    private static long declaredLength(String contentLength) {
        if (contentLength == null || contentLength.isBlank()) {
            return -1L;
        }
        try {
            return Long.parseLong(contentLength.trim());
        } catch (NumberFormatException malformed) {
            return -1L;
        }
    }

    private NativePath parseNativePath(String path) {
        List<String> segments = Arrays.stream(path.split("/"))
            .filter(s -> !s.isBlank())
            .toList();
        for (String segment : segments) {
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("path segment '" + segment + "' is not allowed");
            }
        }
        return new NativePath(segments);
    }
}
