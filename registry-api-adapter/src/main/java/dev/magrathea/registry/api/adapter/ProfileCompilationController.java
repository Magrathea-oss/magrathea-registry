package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.ProfileInheritanceCycleException;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Inbound HTTP adapter for profile compilation (REQ-PRO-001).
 *
 * <p>Thin adapter following {@code extract -> delegate -> response}: it extracts
 * the request, delegates parsing to the {@link ProfileYamlParser} port and
 * compilation to the {@link ProfileCompilationService} use case, and maps the
 * outcome to a JSON response. It contains no domain rules.</p>
 *
 * <p>Reactive cardinality is preserved: parsing resolves each document as
 * {@code Mono<ProfileDocument>} (0..1), compilation is a {@code Flux} of one
 * result per profile, and the controller returns a single {@code Mono} response.
 * No production chain blocks or subscribes.</p>
 */
@RestController
public final class ProfileCompilationController {

    private final ProfileYamlParser parser;
    private final ProfileCompilationService service;

    public ProfileCompilationController(ProfileYamlParser parser, ProfileCompilationService service) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.service = Objects.requireNonNull(service, "service");
    }

    /**
     * Compiles the requested profiles and returns validated-abstract vs
     * instantiated-repository outcomes as JSON.
     *
     * @param request the JSON body carrying inline YAML documents or profile ids
     * @return {@code Mono} of the HTTP response: 200 with the compilation results,
     *         409 on an inheritance cycle, 400 on an invalid request
     */
    @PostMapping("/profiles/compile")
    public Mono<ResponseEntity<Object>> compile(@RequestBody CompileRequest request) {
        if (request.profiles().isEmpty()) {
            return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body((Object) new CompileError("INVALID_REQUEST", "profiles must contain at least one entry")));
        }

        List<Mono<ProfileDocument>> parsed = request.profiles().stream().map(this::parseEntry).toList();
        Mono<List<ProfileDocument>> documents = Mono.zip(parsed, values -> {
            List<ProfileDocument> docs = new ArrayList<>(values.length);
            for (Object value : values) {
                docs.add((ProfileDocument) value);
            }
            return docs;
        });

        return documents
            .flatMap(docs -> service.compile(docs).collectList())
            .map(CompileResponse::from)
            .map(response -> ResponseEntity.ok().body((Object) response))
            .onErrorResume(ProfileInheritanceCycleException.class,
                e -> Mono.just(ResponseEntity.status(HttpStatus.CONFLICT)
                    .body((Object) new CompileError("INHERITANCE_CYCLE", e.getMessage()))))
            .onErrorResume(IllegalArgumentException.class,
                e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body((Object) new CompileError("INVALID_REQUEST", e.getMessage()))));
    }

    private Mono<ProfileDocument> parseEntry(String entry) {
        return Mono.defer(() -> parser.parse(resolveYaml(entry)));
    }

    /**
     * Resolves one request entry to profile YAML text: an inline YAML document
     * (contains a mapping colon) is returned as-is; otherwise the entry is treated
     * as a profile id and loaded from the bundled resources ({@code /profiles/<id>.yaml}).
     */
    private String resolveYaml(String entry) {
        if (entry.contains(":")) {
            return entry;
        }
        String resource = "/profiles/" + entry + ".yaml";
        try (InputStream in = ProfileCompilationController.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException(
                    "profile id '" + entry + "' not found in bundled resources (looked for '" + resource + "')");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("failed to read profile resource '" + resource + "'", e);
        }
    }
}
