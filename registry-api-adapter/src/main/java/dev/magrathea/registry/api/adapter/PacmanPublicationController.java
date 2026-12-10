package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.ArtifactTooLargeException;
import dev.magrathea.registry.application.PacmanPublicationConflictException;
import dev.magrathea.registry.application.PacmanPublicationService;
import dev.magrathea.registry.application.PacmanSigningGenerationChangedException;
import dev.magrathea.registry.application.PacmanPublicationSigningUnavailableException;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.UnsupportedRepositoryKindException;
import dev.magrathea.registry.repositoryapplication.PacmanMetadataGenerationUnavailableException;
import dev.magrathea.registry.repositoryapplication.PacmanPackageInvalidException;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateConflictException;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSetStoreException;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Inbound HTTP adapter for package-only server-managed Pacman publication.
 *
 * <p>The adapter follows {@code extract -> delegate -> response}: it copies pooled
 * request buffers into independent application buffers, delegates the streamed body to
 * {@link PacmanPublicationService}, and maps typed outcomes. It contains no signing,
 * package, metadata or publication rules.</p>
 */
@RestController
public final class PacmanPublicationController {

    private final PacmanPublicationService service;

    public PacmanPublicationController(PacmanPublicationService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    /**
     * Accepts package content without a client-selected Native Path and returns success only
     * after a complete generated release set becomes current through its expected-revision switch.
     */
    @PostMapping("/repository/{repo}/packages")
    public Mono<ResponseEntity<Object>> publishPackage(
            @PathVariable String repo,
            @RequestHeader(value = HttpHeaders.CONTENT_LENGTH, required = false) String contentLength,
            @RequestBody Flux<DataBuffer> body) {
        Flux<ByteBuffer> content = body.map(PacmanPublicationController::copyOf);
        return service.publishPackageOnly(repo, content, declaredLength(contentLength))
            .then(Mono.fromSupplier(() -> ResponseEntity.status(HttpStatus.CREATED).build()))
            .onErrorResume(PacmanPublicationSigningUnavailableException.class,
                failure -> Mono.just(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body((Object) PacmanPublicationError.signingUnavailable(failure))))
            .onErrorResume(PacmanPackageInvalidException.class,
                failure -> Mono.just(ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                    .body((Object) PacmanPackageInvalidError.from(failure))))
            .onErrorResume(PacmanReleaseCandidateConflictException.class,
                failure -> Mono.just(ResponseEntity.status(HttpStatus.CONFLICT)
                    .body((Object) PacmanPackageConflictError.from(failure))))
            .onErrorResume(ArtifactTooLargeException.class,
                failure -> error(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                    failure.getMessage()))
            .onErrorResume(RepositoryNotFoundException.class,
                failure -> error(HttpStatus.NOT_FOUND, "REPOSITORY_NOT_FOUND",
                    failure.getMessage()))
            .onErrorResume(UnsupportedRepositoryKindException.class,
                failure -> error(HttpStatus.CONFLICT, "UNSUPPORTED_REPOSITORY_KIND",
                    failure.getMessage()))
            .onErrorResume(PacmanMetadataGenerationUnavailableException.class,
                failure -> error(HttpStatus.SERVICE_UNAVAILABLE, "METADATA_GENERATION_UNAVAILABLE",
                    failure.getMessage()))
            .onErrorResume(PacmanReleaseSetStoreException.class,
                failure -> error(HttpStatus.SERVICE_UNAVAILABLE, "PUBLICATION_UNAVAILABLE",
                    failure.getMessage()))
            .onErrorResume(PacmanSigningGenerationChangedException.class,
                failure -> error(HttpStatus.CONFLICT, "SIGNING_GENERATION_CHANGED",
                    failure.getMessage()))
            .onErrorResume(PacmanPublicationConflictException.class,
                failure -> error(HttpStatus.CONFLICT, "PUBLICATION_CONFLICT",
                    failure.getMessage()));
    }

    private Mono<ResponseEntity<Object>> error(HttpStatus status, String code, String message) {
        return Mono.just(ResponseEntity.status(status)
            .body((Object) new StoreError(code, message)));
    }

    /** Copies and releases one pooled adapter buffer before it crosses the port. */
    private static ByteBuffer copyOf(DataBuffer buffer) {
        ByteBuffer view = buffer.toByteBuffer();
        ByteBuffer copy = ByteBuffer.allocate(view.remaining());
        copy.put(view);
        copy.flip();
        DataBufferUtils.release(buffer);
        return copy;
    }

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
}
