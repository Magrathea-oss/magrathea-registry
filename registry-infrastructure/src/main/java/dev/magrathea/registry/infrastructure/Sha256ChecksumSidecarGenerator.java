package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.ChecksumSidecarGenerator;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;

/**
 * Infrastructure adapter implementing the {@link ChecksumSidecarGenerator} port
 * with the checksum wire layout {@code "<hex>  <basename>"} (REQ-MVN-001).
 *
 * <p>Wire construction lives in this adapter behind the application port; the
 * sidecar is always derived from the Registry-computed Digest and never trusts a
 * client-supplied checksum. The application performs no hand-written
 * structured-string concatenation.</p>
 */
public final class Sha256ChecksumSidecarGenerator implements ChecksumSidecarGenerator {

    @Override
    public Mono<byte[]> generate(Digest digest, String basename) {
        return Mono.fromCallable(() -> (digest.hex() + "  " + basename)
            .getBytes(StandardCharsets.UTF_8))
            .subscribeOn(Schedulers.boundedElastic());
    }
}
