package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.repositoryapplication.PacmanDetachedSignature;
import dev.magrathea.registry.repositoryapplication.PacmanPackageSigner;
import dev.magrathea.registry.repositoryapplication.PacmanSigningUnavailableException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Fail-closed adapter used when no signing-agent, KMS or HSM integration is configured.
 *
 * <p>It never consumes package content, creates signature bytes or falls back to an
 * unsigned result. The typed failure lets the inbound adapter report temporary signing
 * unavailability without exposing key details.</p>
 */
public final class UnavailablePacmanPackageSigner implements PacmanPackageSigner {

    @Override
    public Mono<PacmanDetachedSignature> signPackage(String repositoryId,
            Flux<ByteBuffer> packageContent) {
        Objects.requireNonNull(repositoryId, "repositoryId");
        Objects.requireNonNull(packageContent, "packageContent");
        return Mono.error(new PacmanSigningUnavailableException(repositoryId));
    }
}
