package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;

/** Outbound application port for inspecting Pacman package archive metadata. */
public interface PacmanPackageInspector {

    /**
     * Reads a cold package-content stream and derives its canonical identity from the
     * archive metadata, never from an HTTP or upload filename.
     *
     * @param packageContent bounded package content (0..N)
     * @return the inspected package identity, or a typed invalid-package failure (0..1)
     */
    Mono<PacmanPackageIdentity> inspect(Flux<ByteBuffer> packageContent);
}
