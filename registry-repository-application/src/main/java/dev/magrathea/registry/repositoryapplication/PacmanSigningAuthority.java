package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;

/**
 * Outbound application port for creating Pacman-compatible detached signatures over package
 * archives and generated repository metadata.
 *
 * <p>Content is supplied as a cold stream of independent byte buffers so a signing agent, KMS or
 * HSM adapter can consume staged content without requiring it in memory. The result carries only
 * public key identity, key generation and detached-signature bytes; private key material never
 * crosses this port.</p>
 */
public interface PacmanSigningAuthority {

    /** Creates one detached signature over the supplied package or repository document. */
    Mono<PacmanDetachedSignature> signDetached(String repositoryId,
            Flux<ByteBuffer> content);
}
