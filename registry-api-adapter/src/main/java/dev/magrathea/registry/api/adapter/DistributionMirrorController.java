package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.UnsupportedRepositoryKindException;
import dev.magrathea.registry.domain.NativePath;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Objects;

/**
 * Inbound HTTP adapter for the repository distribution mirror layout
 * (REQ-PAC-001).
 *
 * <p>Thin adapter following {@code extract -> delegate -> response}: it extracts
 * the repository id, the architecture and the file name from the URL, delegates
 * the read to the {@link HostedArtifactService} use case at the Native Path
 * {@code os/{arch}/{file}}, and returns the stored bytes unchanged. The read path
 * performs no transformation, no digest computation and no document generation,
 * and the adapter holds no repository logic.</p>
 *
 * <p>Reactive cardinality is preserved: the read result is a {@code Mono} (0..1)
 * and no production chain blocks or subscribes. An absent file completes empty and
 * maps to 404; an unmounted repository and a repository whose kind this route
 * cannot serve map to 404 as well, so a client never sees a server error for them.
 * The distribution mirror layout is fixed in this route rather than carried by the
 * compiled profile: profile-carried protocol selection is still unimplemented and
 * is tracked as debt, so any hosted Repository that publishes a file under the
 * layout is served at the layout address.</p>
 */
@RestController
public final class DistributionMirrorController {

    private final HostedArtifactService service;

    public DistributionMirrorController(HostedArtifactService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    /**
     * Returns the published file addressed by the distribution mirror layout
     * ({@code 200} with the stored bytes), or {@code 404} when the file is absent,
     * the repository is unmounted, or the repository kind cannot serve it, or
     * {@code 400} when the URL segments cannot form a Native Path.
     */
    @GetMapping("/{repository}/os/{architecture}/{file}")
    public Mono<ResponseEntity<Object>> getDistributionFile(
            @PathVariable String repository, @PathVariable String architecture, @PathVariable String file) {
        return Mono.defer(() -> {
            NativePath nativePath = new NativePath(List.of("os", architecture, file));
            return service.read(repository, nativePath)
                .map(bytes -> ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .body((Object) bytes))
                .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build())
                .onErrorResume(RepositoryNotFoundException.class,
                    e -> Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body((Object) new StoreError("REPOSITORY_NOT_FOUND", e.getMessage()))))
                .onErrorResume(UnsupportedRepositoryKindException.class,
                    e -> Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body((Object) new StoreError("UNSUPPORTED_REPOSITORY_KIND", e.getMessage()))));
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }
}
