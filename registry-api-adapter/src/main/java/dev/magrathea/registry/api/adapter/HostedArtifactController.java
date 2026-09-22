package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.ArtifactTooLargeException;
import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.PathKind;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.UnsupportedRepositoryKindException;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.ReferenceExistsException;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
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
 * <p>Reactive cardinality is preserved: the publication body is a streamed
 * {@code Flux<DataBuffer>} (0..N) handed to the use case as {@code Flux<ByteBuffer>},
 * the store/read results are {@code Mono} (0..1), and no production chain blocks or
 * subscribes. A missing document completes empty and maps to 404.</p>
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

    public HostedArtifactController(HostedArtifactService service) {
        this.service = Objects.requireNonNull(service, "service");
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
     * Returns the document addressed by the Native Path: the artifact bytes
     * ({@code 200}), the Registry-computed checksum sidecar ({@code 200}), or the
     * deterministic A-level metadata ({@code 200}), or {@code 404} when the
     * repository is unconfigured or the document is absent.
     *
     * <p>Content-Type routing is delegated to the profile-driven
     * {@code HostedArtifactService#classifyPath}; the adapter performs no
     * hard-coded suffix rules.</p>
     */
    @GetMapping("/repository/{repo}/{*path}")
    public Mono<ResponseEntity<Object>> getArtifactOrDocument(
            @PathVariable String repo, @PathVariable String path) {
        return Mono.defer(() -> {
            NativePath nativePath = parseNativePath(path);
            return service.classifyPath(repo, nativePath)
                .flatMap(kind -> switch (kind) {
                    case ABSENT_REPOSITORY -> Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
                    case CHECKSUM_SIDECAR -> service.read(repo, nativePath)
                        .map(bytes -> ResponseEntity.ok()
                            .contentType(MediaType.TEXT_PLAIN)
                            .body((Object) new String(bytes, StandardCharsets.UTF_8)))
                        .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
                    case METADATA -> service.read(repo, nativePath)
                        .map(bytes -> ResponseEntity.ok()
                            .contentType(MediaType.APPLICATION_JSON)
                            .body((Object) new String(bytes, StandardCharsets.UTF_8)))
                        .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
                    default -> service.read(repo, nativePath)
                        .map(bytes -> ResponseEntity.ok()
                            .contentType(MediaType.APPLICATION_OCTET_STREAM)
                            .body((Object) bytes))
                        .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
                });
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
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
