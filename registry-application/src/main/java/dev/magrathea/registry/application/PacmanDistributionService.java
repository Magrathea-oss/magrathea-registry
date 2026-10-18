package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.NativePath;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves Pacman distribution paths while preserving package identity.
 *
 * <p>A package whose inspected {@code .PKGINFO} architecture is {@code any} has the
 * canonical stored path {@code os/any/<filename>}. Pacman clients request package
 * archives beneath their configured client architecture, so this use case falls back
 * from an absent {@code os/<client-arch>/<filename>} reference to the canonical
 * {@code os/any/<filename>} reference for an {@code -any.pkg.tar.zst} package and its
 * detached signature. Other paths are resolved without aliasing.</p>
 */
public final class PacmanDistributionService {

    private static final String PACKAGE_SUFFIX = ".pkg.tar.zst";
    private final HostedArtifactService hostedArtifacts;

    public PacmanDistributionService(HostedArtifactService hostedArtifacts) {
        this.hostedArtifacts = Objects.requireNonNull(hostedArtifacts, "hostedArtifacts");
    }

    /**
     * Resolves the requested Pacman mirror path to the reference that supplies its bytes.
     *
     * @param repositoryId mounted Repository id
     * @param requestedPath requested {@code os/{client-architecture}/{filename}} path
     * @return the content metadata and canonical source path, or empty if neither path is published
     */
    public Mono<PacmanDistributionArtifact> resolve(String repositoryId, NativePath requestedPath) {
        Objects.requireNonNull(requestedPath, "requestedPath");
        return hostedArtifacts.readStreamMetadata(repositoryId, requestedPath)
            .map(metadata -> new PacmanDistributionArtifact(requestedPath, metadata))
            .switchIfEmpty(Mono.defer(() -> anyPackagePath(requestedPath)
                .map(alias -> hostedArtifacts.readStreamMetadata(repositoryId, alias)
                    .map(metadata -> new PacmanDistributionArtifact(alias, metadata)))
                .orElseGet(Mono::empty)));
    }

    /** Reads bytes from the resolved immutable source path. */
    public Flux<ByteBuffer> readStream(String repositoryId,
            PacmanDistributionArtifact artifact, long offset, long length) {
        Objects.requireNonNull(artifact, "artifact");
        return hostedArtifacts.readStream(repositoryId, artifact.sourcePath(), offset, length);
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
