package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.NativePath;

import java.util.Objects;

/**
 * A resolved Pacman distribution request and the stored path that supplies its bytes.
 * The source path can differ from the requested path for an architecture-{@code any}
 * package, whose canonical identity remains under {@code os/any}.
 */
public record PacmanDistributionArtifact(NativePath sourcePath,
        HostedArtifactStreamMetadata metadata) {

    public PacmanDistributionArtifact {
        Objects.requireNonNull(sourcePath, "sourcePath");
        Objects.requireNonNull(metadata, "metadata");
    }
}
