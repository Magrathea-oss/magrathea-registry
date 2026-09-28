package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;

/**
 * Outbound application port for creating a detached signature over Pacman package
 * content.
 *
 * <p>The package is supplied as a cold stream of independent byte buffers so a signing
 * agent, KMS or HSM adapter can consume staged content without requiring it in memory.
 * The result carries only public key identity, key generation and detached-signature
 * bytes; private key material never crosses this port.</p>
 */
public interface PacmanPackageSigner {

    /**
     * Creates the detached signature for one staged package.
     *
     * @param repositoryId Repository whose configured signing authority is used
     * @param packageContent cold staged package-content stream (0..N)
     * @return one detached signature, or a typed signing failure (0..1)
     */
    Mono<PacmanDetachedSignature> signPackage(String repositoryId,
            Flux<ByteBuffer> packageContent);
}
