package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Package identity and immutable package/signature content in one release generation. */
public record PacmanReleasePackage(PacmanPackageIdentity identity, Digest digest, long size,
        Optional<PacmanReleaseAsset> signature, String signingGeneration) {

    public PacmanReleasePackage {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(digest, "digest");
        signature = Objects.requireNonNull(signature, "signature");
        Objects.requireNonNull(signingGeneration, "signingGeneration");
        if (size < 1L) {
            throw new IllegalArgumentException("release package size must be positive");
        }
        if (signature.isEmpty() != signingGeneration.isEmpty()) {
            throw new IllegalArgumentException("signature and signing generation must be present together");
        }
        signature.ifPresent(asset -> {
            if (!asset.path().equals(signaturePath(identity.nativePath()))) {
                throw new IllegalArgumentException("package signature must use the canonical adjacent Native Path");
            }
        });
    }

    private static NativePath signaturePath(NativePath path) {
        java.util.ArrayList<String> segments = new java.util.ArrayList<>(path.segments());
        int last = segments.size() - 1;
        segments.set(last, segments.get(last) + ".sig");
        return new NativePath(List.copyOf(segments));
    }
}
