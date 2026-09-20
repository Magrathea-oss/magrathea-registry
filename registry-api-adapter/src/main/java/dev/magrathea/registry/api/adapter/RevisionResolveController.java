package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.HostedArtifactReadResult;
import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.UnsupportedRepositoryKindException;
import dev.magrathea.registry.domain.NativePath;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Inbound HTTP adapter for the hosted model revision resolve layout (REQ-HF-001).
 *
 * <p>Thin adapter following {@code extract -> delegate -> response}: it extracts
 * the repository id, the model owner, the model name, the revision and the file
 * path from the URL, delegates the read to the {@link HostedArtifactService} use
 * case at the Native Path {@code {owner}/{model}/files/{path}}, and returns the
 * stored bytes unchanged with the Registry-computed digest as the {@code ETag},
 * the stored content length, and the resolved revision as {@code X-Repo-Commit}.
 * The read path performs no transformation, no digest recomputation and no
 * document generation, and the adapter holds no repository logic. The served
 * response carries no synthetic media type: the Registry does not store a
 * content type for hosted artifacts, so none is claimed.</p>
 *
 * <p>The resolve layout and the accepted revision are fixed in this route rather
 * than carried by the compiled profile: profile-carried protocol selection is
 * still unimplemented and is tracked as debt, so any hosted Repository that
 * publishes a model file under the layout is served at the layout address. The
 * route accepts only the default revision {@code main} and rejects every other
 * revision with 404, because the revision projection (a revision resolving to a
 * committed snapshot of published references) is not implemented yet; that gap is
 * tracked as debt and does not silently reinterpret a named revision as the
 * current published state.</p>
 *
 * <p>Reactive cardinality is preserved: the read result is a {@code Mono} (0..1)
 * and no production chain blocks or subscribes. An absent file completes empty and
 * maps to 404; an unmounted repository and a repository whose kind this route
 * cannot serve map to 404 as well, so a client never sees a server error for them.
 * A {@code HEAD} request returns the same identity headers with the stored content
 * length and no body, so a client can probe size and digest before downloading.</p>
 */
@RestController
public final class RevisionResolveController {

    /** The only revision this route accepts until the revision projection exists. */
    static final String DEFAULT_REVISION = "main";

    private final HostedArtifactService service;

    public RevisionResolveController(HostedArtifactService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    /**
     * Returns the published model file addressed by the resolve layout
     * ({@code 200} with the stored bytes and the identity headers), or
     * {@code 404} when the file is absent, the revision is not the default
     * revision, the repository is unmounted, or the repository kind cannot serve
     * it, or {@code 400} when the URL segments cannot form a Native Path. A
     * {@code HEAD} request returns the identity headers with the stored content
     * length and no body.
     */
    @RequestMapping(value = "/{repository}/{owner}/{model}/resolve/{revision}/{*path}",
        method = {RequestMethod.GET, RequestMethod.HEAD})
    public Mono<ResponseEntity<Object>> resolveModelFile(
            @PathVariable String repository, @PathVariable String owner, @PathVariable String model,
            @PathVariable String revision, @PathVariable String path, RequestMethod method) {
        return Mono.defer(() -> {
            if (!DEFAULT_REVISION.equals(revision)) {
                return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body((Object) new StoreError("REVISION_NOT_RESOLVED",
                        "revision '" + revision + "' is not resolved by this Registry")));
            }
            NativePath nativePath = parseNativePath(owner, model, path);
            return service.readResolved(repository, nativePath)
                .map(result -> response(result, method))
                .defaultIfEmpty(notFound("MODEL_FILE_NOT_FOUND",
                    "no published model file at '" + nativePath + "'"))
                .onErrorResume(RepositoryNotFoundException.class,
                    e -> Mono.just(notFound("REPOSITORY_NOT_FOUND", e.getMessage())))
                .onErrorResume(UnsupportedRepositoryKindException.class,
                    e -> Mono.just(notFound("UNSUPPORTED_REPOSITORY_KIND", e.getMessage())));
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new StoreError("INVALID_PATH", e.getMessage()))));
    }

    private ResponseEntity<Object> response(HostedArtifactReadResult result, RequestMethod method) {
        HttpHeaders headers = new HttpHeaders();
        headers.setETag("\"" + result.digest().hex() + "\"");
        headers.set("X-Repo-Commit", DEFAULT_REVISION);
        headers.setContentLength(result.size());
        if (RequestMethod.HEAD.equals(method)) {
            return new ResponseEntity<>(headers, HttpStatus.OK);
        }
        return new ResponseEntity<>(result.bytes(), headers, HttpStatus.OK);
    }

    private ResponseEntity<Object> notFound(String code, String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
            .body((Object) new StoreError(code, message));
    }

    private NativePath parseNativePath(String owner, String model, String path) {
        List<String> fileSegments = Arrays.stream(path.split("/"))
            .filter(s -> !s.isBlank())
            .toList();
        for (String segment : fileSegments) {
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("path segment '" + segment + "' is not allowed");
            }
        }
        List<String> segments = new java.util.ArrayList<>(2 + fileSegments.size() + 1);
        segments.add(owner);
        segments.add(model);
        segments.add("files");
        segments.addAll(fileSegments);
        return new NativePath(segments);
    }
}
