package dev.magrathea.registry.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.AlevelMetadataGenerator;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Infrastructure adapter implementing the {@link AlevelMetadataGenerator} port
 * with a deterministic JSON metadata document (REQ-MVN-001).
 *
 * <p>The metadata is generated deterministically from the artifact's Native Path
 * and the Registry-computed Digest and served alongside the artifact. The JSON
 * wire construction is delegated to the maintained Jackson {@link ObjectMapper};
 * the application performs no hand-written structured-string concatenation.</p>
 */
public final class JacksonAlevelMetadataGenerator implements AlevelMetadataGenerator {

    private final ObjectMapper objectMapper;

    public JacksonAlevelMetadataGenerator() {
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public Mono<byte[]> generate(Digest digest, NativePath path) {
        return Mono.fromCallable(() -> {
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("artifact", path.toString());
            document.put("digest", "sha256:" + digest.hex());
            document.put("generatedBy", "magrathea-registry");
            return objectMapper.writeValueAsBytes(document);
        }).subscribeOn(Schedulers.boundedElastic());
    }
}
