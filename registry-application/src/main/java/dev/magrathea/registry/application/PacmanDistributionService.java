package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.PacmanCurrentRelease;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseAsset;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSet;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSetStore;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves Pacman distribution paths against the current immutable release set, while preserving
 * a transitional direct-reference path for repositories that have not yet published a release set.
 */
public final class PacmanDistributionService {

    private static final String PACKAGE_SUFFIX = ".pkg.tar.zst";
    private final HostedArtifactService hostedArtifacts;
    private final PacmanReleaseSetStore releaseSets;
    private final BlobStore blobs;

    public PacmanDistributionService(HostedArtifactService hostedArtifacts,
            PacmanReleaseSetStore releaseSets, BlobStore blobs) {
        this.hostedArtifacts = Objects.requireNonNull(hostedArtifacts, "hostedArtifacts");
        this.releaseSets = Objects.requireNonNull(releaseSets, "releaseSets");
        this.blobs = Objects.requireNonNull(blobs, "blobs");
    }

    /** Resolves a client mirror path, pinning this response to the one current release revision read. */
    public Mono<PacmanDistributionArtifact> resolve(String repositoryId, NativePath requestedPath) {
        Objects.requireNonNull(requestedPath, "requestedPath");
        return hostedArtifacts.requireHostedRepository(repositoryId)
            .then(releaseSets.current(repositoryId))
            .flatMap(current -> current.map(release -> resolveFromRelease(release, requestedPath))
                .orElseGet(() -> resolveHostedReference(repositoryId, requestedPath)));
    }

    /** Streams the immutable Blob selected during resolution, so a pointer switch cannot change a range mid-request. */
    public Flux<ByteBuffer> readStream(String repositoryId,
            PacmanDistributionArtifact artifact, long offset, long length) {
        Objects.requireNonNull(repositoryId, "repositoryId");
        Objects.requireNonNull(artifact, "artifact");
        return blobs.readStream(artifact.metadata().digest(), offset, length);
    }

    private Mono<PacmanDistributionArtifact> resolveFromRelease(PacmanCurrentRelease current,
            NativePath requestedPath) {
        PacmanReleaseSet releaseSet = current.releaseSet();
        NativePath canonical = anyPackagePath(requestedPath).orElse(requestedPath);
        return releaseSet.assetAt(canonical)
            .map(asset -> Mono.just(asArtifact(asset)))
            .orElseGet(Mono::empty);
    }

    private Mono<PacmanDistributionArtifact> resolveHostedReference(String repositoryId,
            NativePath requestedPath) {
        return hostedArtifacts.readStreamMetadata(repositoryId, requestedPath)
            .map(metadata -> new PacmanDistributionArtifact(requestedPath, metadata))
            .switchIfEmpty(Mono.defer(() -> anyPackagePath(requestedPath)
                .map(alias -> hostedArtifacts.readStreamMetadata(repositoryId, alias)
                    .map(metadata -> new PacmanDistributionArtifact(alias, metadata)))
                .orElseGet(Mono::empty)));
    }

    private PacmanDistributionArtifact asArtifact(PacmanReleaseAsset asset) {
        return new PacmanDistributionArtifact(asset.path(),
            new HostedArtifactStreamMetadata(asset.digest(), asset.size()));
    }

    private Optional<NativePath> anyPackagePath(NativePath requestedPath) {
        List<String> segments = requestedPath.segments();
        if (segments.size() != 3 || !segments.get(0).equals("os")
                || segments.get(1).equals("any")) {
            return Optional.empty();
        }
        String filename = segments.get(2);
        String packageFilename = filename.endsWith(".sig")
            ? filename.substring(0, filename.length() - ".sig".length())
            : filename;
        if (!packageFilename.endsWith("-any" + PACKAGE_SUFFIX)) {
            return Optional.empty();
        }
        return Optional.of(new NativePath(List.of("os", "any", filename)));
    }
}
