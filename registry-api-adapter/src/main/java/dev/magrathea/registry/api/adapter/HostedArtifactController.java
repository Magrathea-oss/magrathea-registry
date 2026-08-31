package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.PathKind;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.UnsupportedRepositoryKindException;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.ReferenceExistsException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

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
 * <p>Reactive cardinality is preserved: the request body is {@code Mono<byte[]>}
 * (0..1), the store/read results are {@code Mono} (0..1), and no production chain
 * blocks or subscribes. A missing document completes empty and maps to 404.</p>
 */
@RestController
public final class HostedArtifactController {

    private final HostedArtifactService service;

    public HostedArtifactController(HostedArtifactService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    /**
     * Stores the request body bytes as the artifact at the Native Path and returns
     * {@code 201} with the Registry-computed digest, sidecar, and metadata, or
     * {@code 403} when the client attempts to write a Registry-owned path
     * (checksum sidecar / metadata), {@code 404} when the repository is
     * unconfigured, or {@code 409} on a duplicate/unsupported write.
     */
    @PutMapping("/repository/{repo}/{*path}")
    public Mono<ResponseEntity<Object>> putArtifact(
            @PathVariable String repo, @PathVariable String path, @RequestBody Mono<byte[]> body) {
        return Mono.defer(() -> {
            NativePath nativePath = parseNativePath(path);
            return service.isRegistryOwnedPath(repo, nativePath)
                .flatMap(owned -> {
                    if (owned) {
                        return Mono.just(ResponseEntity.status(HttpStatus.FORBIDDEN)
                            .body((Object) new StoreError("REGISTRY_OWNED_PATH",
                                "client PUT to a Registry-owned path is rejected")));
                    }
                    return body.flatMap(bytes -> service.store(repo, nativePath, bytes))
                        .map(result -> ResponseEntity.status(HttpStatus.CREATED)
                            .body((Object) new StoreResponse(
                                "sha256:" + result.digest().hex(), result.checksumSidecar(), result.metadata())))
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
