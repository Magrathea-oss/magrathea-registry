package dev.magrathea.registry.api.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.HostedArtifactStreamMetadata;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.UnsupportedRepositoryKindException;
import dev.magrathea.registry.domain.NativePath;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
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
 * stored content unchanged with the Registry-computed digest as the {@code ETag},
 * the served content length, and the resolved revision as {@code X-Repo-Commit}.
 * The read path performs no transformation, no digest recomputation and no
 * document generation, and the adapter holds no repository logic. The served
 * response carries no synthetic media type: the Registry does not store a
 * content type for hosted artifacts, so none is claimed.</p>
 *
 * <p>The served body is declared as {@code Flux<DataBuffer>} and the stored Blob
 * is streamed in bounded chunks, so resuming a partially transferred model
 * download does not need the file resident in memory. A {@code Range} request
 * answers {@code 206 Partial Content} with the exact requested span and the
 * stored total in {@code Content-Range}; an unsatisfiable range answers
 * {@code 416} with that total and no body; a malformed range is ignored per
 * RFC 9110 and the whole file is served. A {@code HEAD} request resolves only the
 * stored metadata, so probing size and digest never reads the content.</p>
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
 * <p>Reactive cardinality is preserved: the metadata is a {@code Mono} (0..1) and
 * the body is a cold {@code Flux} (0..N) with no blocking operator or subscription
 * in the production chain. An absent file completes empty and maps to 404; an
 * unmounted repository and a repository whose kind this route cannot serve map to
 * 404 as well, so a client never sees a server error for them. Error documents
 * are rendered as JSON bytes wrapped in one buffer because the declared body type
 * of a streaming route is a buffer stream.</p>
 */
@RestController
public final class RevisionResolveController {

    /** The only revision this route accepts until the revision projection exists. */
    static final String DEFAULT_REVISION = "main";

    private final HostedArtifactService service;
    private final ObjectMapper json;

    public RevisionResolveController(HostedArtifactService service, ObjectMapper json) {
        this.service = Objects.requireNonNull(service, "service");
        this.json = Objects.requireNonNull(json, "json");
    }

    /**
     * Returns the published model file addressed by the resolve layout ({@code 200}
     * with the stored content and the identity headers, or {@code 206} with the
     * requested byte range), or {@code 404} when the file is absent, the revision
     * is not the default revision, the repository is unmounted, or the repository
     * kind cannot serve it, or {@code 400} when the URL segments cannot form a
     * Native Path. A {@code HEAD} request returns the identity headers with the
     * stored content length and no body, without reading the content.
     */
    @RequestMapping(value = "/{repository}/{owner}/{model}/resolve/{revision}/{*path}",
        method = {RequestMethod.GET, RequestMethod.HEAD})
    public Mono<ResponseEntity<Flux<DataBuffer>>> resolveModelFile(
            @PathVariable String repository, @PathVariable String owner, @PathVariable String model,
            @PathVariable String revision, @PathVariable String path,
            @org.springframework.web.bind.annotation.RequestHeader(value = "Range", required = false)
            String rangeHeader,
            RequestMethod method) {
        return Mono.defer(() -> {
            if (!DEFAULT_REVISION.equals(revision)) {
                return Mono.just(error(HttpStatus.NOT_FOUND, "REVISION_NOT_RESOLVED",
                    "revision '" + revision + "' is not resolved by this Registry"));
            }
            NativePath nativePath = parseNativePath(owner, model, path);
            return service.readStreamMetadata(repository, nativePath)
                .flatMap(metadata -> serveMetadata(repository, nativePath, metadata, revision, rangeHeader,
                    method))
                .defaultIfEmpty(error(HttpStatus.NOT_FOUND, "MODEL_FILE_NOT_FOUND",
                    "no published model file at '" + nativePath + "'"))
                .onErrorResume(RepositoryNotFoundException.class,
                    e -> Mono.just(error(HttpStatus.NOT_FOUND, "REPOSITORY_NOT_FOUND", e.getMessage())))
                .onErrorResume(UnsupportedRepositoryKindException.class,
                    e -> Mono.just(error(HttpStatus.NOT_FOUND, "UNSUPPORTED_REPOSITORY_KIND",
                        e.getMessage())));
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(error(HttpStatus.BAD_REQUEST, "INVALID_PATH", e.getMessage())));
    }

    /**
     * Serves the stored content at the requested span, or answers {@code 416} when
     * the range lies outside the stored file. The identity headers are reported for
     * the whole file and for a partial response alike, so a client can resume a
     * download and still verify the digest it was given.
     */
    private Mono<ResponseEntity<Flux<DataBuffer>>> serveMetadata(String repository, NativePath nativePath,
            HostedArtifactStreamMetadata stored, String revision, String rangeHeader, RequestMethod method) {
        ByteRange requested = ByteRange.of(rangeHeader, stored.size());
        long servedLength = ByteRange.Outcome.PARTIAL == requested.outcome()
            ? requested.length() : stored.size();
        HttpHeaders headers = new HttpHeaders();
        headers.setETag("\"" + stored.digest().hex() + "\"");
        headers.set("X-Repo-Commit", revision);
        headers.setContentLength(servedLength);
        if (RequestMethod.HEAD.equals(method)) {
            return Mono.just(new ResponseEntity<>(headers, HttpStatus.OK));
        }
        return switch (requested.outcome()) {
            case PARTIAL -> stream(repository, nativePath, requested.start(), requested.length(), headers,
                requested.contentRange(), HttpStatus.PARTIAL_CONTENT);
            case UNSATISFIABLE -> Mono.just(notSatisfiable(requested.unqualifiedTotal()));
            case FULL -> stream(repository, nativePath, 0L, stored.size(), headers, null, HttpStatus.OK);
        };
    }

    /**
     * Streams the requested span of the stored file. The {@code Content-Range} of a
     * partial response names the span against the stored total, and the whole file is
     * streamed from byte zero when the request carries no valid range.
     */
    private Mono<ResponseEntity<Flux<DataBuffer>>> stream(String repository, NativePath nativePath, long offset,
            long length, HttpHeaders headers, String contentRange, HttpStatus status) {
        Flux<DataBuffer> body = service.readStream(repository, nativePath, offset, length)
            .map(RevisionResolveController::wrap);
        if (contentRange != null) {
            headers.set("Content-Range", contentRange);
        }
        return Mono.just(new ResponseEntity<Flux<DataBuffer>>(body, headers, status));
    }

    private ResponseEntity<Flux<DataBuffer>> notSatisfiable(String contentRange) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Content-Range", contentRange);
        return new ResponseEntity<Flux<DataBuffer>>(Flux.empty(), headers,
            HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
    }

    /**
     * Renders a typed error document for a response whose body type is the streamed
     * content: the declared body type of a streaming route is a buffer stream, so an
     * error document is written as JSON bytes wrapped in a single buffer rather than
     * as an object the message writers could not encode.
     */
    private ResponseEntity<Flux<DataBuffer>> error(HttpStatus status, String code, String message) {
        byte[] payload = errorDocument(new StoreError(code, message));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setContentLength(payload.length);
        return new ResponseEntity<Flux<DataBuffer>>(Flux.just(wrap(payload)), headers, status);
    }

    private byte[] errorDocument(StoreError error) {
        try {
            return json.writeValueAsBytes(error);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("unable to render the error document " + error.error(), failure);
        }
    }

    private static DataBuffer wrap(byte[] content) {
        return DefaultDataBufferFactory.sharedInstance.wrap(content);
    }

    private static DataBuffer wrap(ByteBuffer content) {
        return DefaultDataBufferFactory.sharedInstance.wrap(content);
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
