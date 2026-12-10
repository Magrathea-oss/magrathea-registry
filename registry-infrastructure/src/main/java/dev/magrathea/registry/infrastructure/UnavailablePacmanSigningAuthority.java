package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.repositoryapplication.PacmanDetachedSignature;
import dev.magrathea.registry.repositoryapplication.PacmanSigningAuthority;
import dev.magrathea.registry.repositoryapplication.PacmanSigningUnavailableException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Fail-closed adapter used when no signing-agent, KMS or HSM integration is configured.
 *
 * <p>It never consumes content, creates signature bytes or falls back to an unsigned result.
 * The typed failure lets the inbound adapter report temporary signing unavailability without
 * exposing key details.</p>
 */
public final class UnavailablePacmanSigningAuthority implements PacmanSigningAuthority {

    @Override
    public Mono<PacmanDetachedSignature> signDetached(String repositoryId,
            Flux<ByteBuffer> content) {
        Objects.requireNonNull(repositoryId, "repositoryId");
        Objects.requireNonNull(content, "content");
        return Mono.error(new PacmanSigningUnavailableException(repositoryId));
    }
}
