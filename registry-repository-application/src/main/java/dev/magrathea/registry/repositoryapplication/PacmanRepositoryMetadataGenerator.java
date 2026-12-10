package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Mono;

import java.util.List;

/**
 * Application port for generating Pacman database and file-list documents from package Blobs.
 * Implementations return cold bounded streams backed by transient storage; the caller owns
 * cleanup of the generated result.
 */
public interface PacmanRepositoryMetadataGenerator {

    /**
     * Generates the native database and file-list archives for each configured client architecture.
     * Packages with architecture {@code any} participate in every target architecture.
     *
     * @param repositoryId Repository owning the generation, for typed failure reporting
     * @param repositoryName Pacman repository name used in the metadata archive
     * @param architectures configured client architectures
     * @param packages complete package set to encode
     * @return streamed metadata and its cleanup action, or a typed generation failure
     */
    Mono<PacmanGeneratedMetadata> generate(String repositoryId, String repositoryName,
            List<String> architectures, List<PacmanPackageSource> packages);
}
