package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.MavenArtifactService;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.ImmutableBlobException;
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
import java.util.Objects;

/**
 * Inbound HTTP adapter for hosted Maven release artifact storage by Native Path
 * (REQ-MVN-001).
 *
 * <p>Thin adapter following {@code extract -> delegate -> response}: it extracts
 * the repository id and Native Path from the URL, delegates storage/read to the
 * {@link MavenArtifactService} use case, and maps the outcome to an HTTP response.
 * It contains no domain rules and no repository logic.</p>
 *
 * <p>Reactive cardinality is preserved: the request body is {@code Mono<byte[]>}
 * (0..1), the store/read results are {@code Mono} (0..1), and no production chain
 * blocks or subscribes. A missing Blob completes empty and maps to 404.</p>
 */
@RestController
public final class MavenArtifactController {

    private final MavenArtifactService service;

    public MavenArtifactController(MavenArtifactService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    /**
     * Stores the request body bytes as the artifact at the Native Path and returns
     * {@code 201} with the Registry-computed digest and sidecar, or {@code 409}
     * when the target is an already-stored immutable Blob.
     */
    @PutMapping("/repository/{repo}/{*path}")
    public Mono<ResponseEntity<Object>> putArtifact(
            @PathVariable String repo, @PathVariable String path, @RequestBody Mono<byte[]> body) {
        NativePath nativePath = parseNativePath(path);
        return body.flatMap(bytes -> service.store(repo, nativePath, bytes))
            .map(result -> (Object) new StoreResponse(
                "sha256:" + result.digest().hex(), result.sha256Sidecar()))
            .map(response -> ResponseEntity.status(HttpStatus.CREATED).body(response))
            .onErrorResume(ImmutableBlobException.class,
                e -> Mono.just(ResponseEntity.status(HttpStatus.CONFLICT)
                    .body((Object) new StoreError("IMMUTABLE_BLOB", e.getMessage()))));
    }

    /**
     * Returns the stored artifact bytes ({@code 200}) or the Registry-computed
     * digest sidecar ({@code 200}), or {@code 404} when the Blob is absent.
     *
     * <p>Spring rejects a {@code {*path}.sha256} suffix in one path segment, so
     * the {@code .sha256} sidecar is routed by suffix here: a request ending in
     * {@code .sha256} delegates to {@code readSidecar}, otherwise to {@code read}.
     * This is URL routing only; no domain or repository logic lives in the adapter.</p>
     */
    @GetMapping("/repository/{repo}/{*path}")
    public Mono<ResponseEntity<Object>> getArtifactOrSidecar(
            @PathVariable String repo, @PathVariable String path) {
        if (path.endsWith(".sha256")) {
            String artifactPath = path.substring(0, path.length() - ".sha256".length());
            NativePath nativePath = parseNativePath(artifactPath);
            return service.readSidecar(repo, nativePath)
                .map(bytes -> ResponseEntity.ok()
                    .contentType(MediaType.TEXT_PLAIN)
                    .body((Object) new String(bytes, StandardCharsets.UTF_8)))
                .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }
        NativePath nativePath = parseNativePath(path);
        return service.read(repo, nativePath)
            .map(bytes -> ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body((Object) bytes))
            .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
    }

    private NativePath parseNativePath(String path) {
        return new NativePath(Arrays.stream(path.split("/"))
            .filter(s -> !s.isBlank())
            .toList());
    }
}
