package dev.magrathea.registry.api.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.HostedArtifactStreamMetadata;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.UnsupportedRepositoryKindException;
import dev.magrathea.registry.domain.NativePath;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 * <p>The served body is declared as {@code Flux<DataBuffer>} and the response
 * carries the stored content length: the Blob store streams the stored Blob in
 * bounded chunks, so a multi-gigabyte published file is served without ever being
 * materialized as a {@code byte[]} in the request path, and the client sees an
 * exact length rather than a chunked transfer.</p>
 *
 * <p>A {@code Range} request is served with {@code 206 Partial Content} carrying the
 * exact requested byte range, so a client can resume a partially transferred
 * file: an open-ended range ({@code bytes=N-}) serves the suffix from byte N, a
 * bounded range ({@code bytes=X-Y}) serves the inclusive byte span, a suffix range
 * ({@code bytes=-N}) serves the last N bytes, and an unsatisfiable range returns
 * {@code 416} with {@code Content-Range: bytes *}/{size} and no body. A malformed
 * {@code Range} value is ignored per RFC 9110 and the full file is served with
 * {@code 200}.</p>
 *
 * <p>The distribution mirror layout is fixed in this route rather than carried by
 * the compiled profile: profile-carried protocol selection is still unimplemented
 * and is tracked as debt, so any hosted Repository that publishes a file under
 * the layout is served at the layout address.</p>
 *
 * <p>Reactive cardinality is preserved: the identity lookup is a {@code Mono}
 * (0..1), the body is a {@code Flux} (0..N), and no production chain blocks or
 * subscribes. An absent file completes empty and maps to 404; an unmounted
 * repository and a repository whose kind this route cannot serve map to 404 as
 * well, so a client never sees a server error for them.</p>
 */
@RestController
public final class DistributionMirrorController {

    private static final Pattern RANGE_PATTERN = Pattern.compile("^bytes=(\\d*)-(\\d*)$");
    private static final DataBufferFactory BUFFERS = DefaultDataBufferFactory.sharedInstance;

    private final HostedArtifactService service;
    private final ObjectMapper json;

    public DistributionMirrorController(HostedArtifactService service, ObjectMapper json) {
        this.service = Objects.requireNonNull(service, "service");
        this.json = Objects.requireNonNull(json, "json");
    }

    /**
     * Returns the published file addressed by the distribution mirror layout
     * ({@code 200} with the stored bytes, or {@code 206 Partial Content} for a
     * satisfiable {@code Range} request), or {@code 404} when the file is absent,
     * the repository is unmounted, or the repository kind cannot serve it, or
     * {@code 400} when the URL segments cannot form a Native Path.
     */
    @GetMapping("/{repository}/os/{architecture}/{file}")
    public Mono<ResponseEntity<Flux<DataBuffer>>> getDistributionFile(
            @PathVariable String repository, @PathVariable String architecture, @PathVariable String file,
            @RequestHeader(value = "Range", required = false) String range) {
        return Mono.defer(() -> {
            NativePath nativePath = new NativePath(List.of("os", architecture, file));
            return service.readStreamMetadata(repository, nativePath)
                .flatMap(metadata -> serve(repository, nativePath, metadata, range))
                .defaultIfEmpty(notFound("MODEL_FILE_NOT_FOUND",
                    "no published file at '" + nativePath + "'"))
                .onErrorResume(RepositoryNotFoundException.class,
                    e -> Mono.just(notFound("REPOSITORY_NOT_FOUND", e.getMessage())))
                .onErrorResume(UnsupportedRepositoryKindException.class,
                    e -> Mono.just(notFound("UNSUPPORTED_REPOSITORY_KIND", e.getMessage())));
        }).onErrorResume(IllegalArgumentException.class,
            e -> Mono.just(invalidPath(e.getMessage())));
    }

    private Mono<ResponseEntity<Flux<DataBuffer>>> serve(String repository, NativePath nativePath,
            HostedArtifactStreamMetadata metadata, String range) {
        long size = metadata.size();
        if (range == null) {
            return Mono.just(fullResponse(repository, nativePath, metadata, size));
        }
        Matcher matcher = RANGE_PATTERN.matcher(range.trim());
        if (!matcher.matches()) {
            // A syntactically invalid Range is ignored per RFC 9110.
            return Mono.just(fullResponse(repository, nativePath, metadata, size));
        }
        String first = matcher.group(1);
        String last = matcher.group(2);
        if (first.isEmpty() && last.isEmpty()) {
            return Mono.just(fullResponse(repository, nativePath, metadata, size));
        }
        long start;
        long end;
        if (first.isEmpty()) {
            // bytes=-N: the last N bytes of the file.
            long suffix = Long.parseLong(last);
            if (suffix == 0L) {
                return Mono.just(notSatisfiable(size));
            }
            start = Math.max(0L, size - suffix);
            end = size - 1L;
        } else if (last.isEmpty()) {
            // bytes=N-: the suffix from byte N, which is how a client resumes a
            // partially transferred download.
            start = Long.parseLong(first);
            end = size - 1L;
        } else {
            start = Long.parseLong(first);
            end = Math.min(Long.parseLong(last), size - 1L);
        }
        if (start > end) {
            return Mono.just(notSatisfiable(size));
        }
        return Mono.just(partialResponse(repository, nativePath, metadata, start, end));
    }

    private ResponseEntity<Flux<DataBuffer>> fullResponse(String repository, NativePath nativePath,
            HostedArtifactStreamMetadata metadata, long size) {
        return body(repository, nativePath, 0L, size, contentHeaders(size, null), HttpStatus.OK);
    }

    private ResponseEntity<Flux<DataBuffer>> partialResponse(String repository, NativePath nativePath,
            HostedArtifactStreamMetadata metadata, long start, long end) {
        long length = end - start + 1L;
        HttpHeaders headers = contentHeaders(length, "bytes " + start + "-" + end + "/" + metadata.size());
        return body(repository, nativePath, start, length, headers, HttpStatus.PARTIAL_CONTENT);
    }

    private ResponseEntity<Flux<DataBuffer>> notSatisfiable(long size) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Content-Range", "bytes */" + size);
        return new ResponseEntity<Flux<DataBuffer>>(Flux.empty(), headers, HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
    }

    private ResponseEntity<Flux<DataBuffer>> body(String repository, NativePath nativePath,
            long offset, long length, HttpHeaders headers, HttpStatus status) {
        Flux<DataBuffer> stream = service.readStream(repository, nativePath, offset, length)
            .map(DistributionMirrorController::wrap);
        return new ResponseEntity<Flux<DataBuffer>>(stream, headers, status);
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

    private static DataBuffer wrap(ByteBuffer buffer) {
        return BUFFERS.wrap(buffer);
    }

    private ResponseEntity<Flux<DataBuffer>> notFound(String code, String message) {
        return error(HttpStatus.NOT_FOUND, new StoreError(code, message));
    }

    private ResponseEntity<Flux<DataBuffer>> invalidPath(String message) {
        return error(HttpStatus.BAD_REQUEST, new StoreError("INVALID_PATH", message));
    }

    /**
     * Renders a typed error document for a response whose body type is the streamed
     * content. The declared body type of this route is {@code Flux<DataBuffer>}, so
     * the error document is written as JSON bytes wrapped in a single buffer rather
     * than as an object the message writers could not encode for an octet-stream
     * response.
     */
    private ResponseEntity<Flux<DataBuffer>> error(HttpStatus status, StoreError error) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        byte[] payload;
        try {
            payload = json.writeValueAsBytes(error);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("unable to render the error document " + error.error(), failure);
        }
        headers.setContentLength(payload.length);
        return new ResponseEntity<Flux<DataBuffer>>(Flux.just(BUFFERS.wrap(payload)), headers, status);
    }
}
