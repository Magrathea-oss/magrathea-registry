package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable publication document for one complete Pacman repository generation.
 * It contains no mutable current pointer; the release-set store switches that pointer separately.
 */
public record PacmanReleaseSet(String repositoryId, String generationId,
        Optional<Digest> parentRevision, RepositorySigningPolicy signingPolicy,
        String signingGeneration, List<String> architectures, List<PacmanReleasePackage> packages,
        List<PacmanReleaseAsset> assets) {

    public PacmanReleaseSet {
        if (repositoryId == null || repositoryId.isBlank()) {
            throw new IllegalArgumentException("repositoryId must not be blank");
        }
        if (generationId == null || generationId.isBlank()) {
            throw new IllegalArgumentException("generationId must not be blank");
        }
        parentRevision = Objects.requireNonNull(parentRevision, "parentRevision");
        Objects.requireNonNull(signingPolicy, "signingPolicy");
        Objects.requireNonNull(signingGeneration, "signingGeneration");
        if (signingPolicy == RepositorySigningPolicy.SERVER && signingGeneration.isBlank()) {
            throw new IllegalArgumentException("server-signed release must identify its signing generation");
        }
        if (signingPolicy == RepositorySigningPolicy.DISABLED && !signingGeneration.isEmpty()) {
            throw new IllegalArgumentException("unsigned release must not identify a signing generation");
        }
        architectures = List.copyOf(Objects.requireNonNull(architectures, "architectures"));
        packages = List.copyOf(Objects.requireNonNull(packages, "packages"));
        assets = List.copyOf(Objects.requireNonNull(assets, "assets"));
        if (architectures.isEmpty() || packages.isEmpty() || assets.isEmpty()) {
            throw new IllegalArgumentException("a complete release set must contain architectures, packages and assets");
        }
        if (new HashSet<>(architectures).size() != architectures.size()) {
            throw new IllegalArgumentException("release architectures must be unique");
        }
        Map<NativePath, PacmanReleaseAsset> assetsByPath = new HashMap<>();
        for (PacmanReleaseAsset asset : assets) {
            if (assetsByPath.putIfAbsent(asset.path(), asset) != null) {
                throw new IllegalArgumentException("release assets must have unique Native Paths");
            }
        }
        Set<NativePath> expectedAssets = new HashSet<>();
        Set<NativePath> identities = new HashSet<>();
        for (PacmanReleasePackage releasePackage : packages) {
            PacmanPackageIdentity identity = releasePackage.identity();
            if (!identities.add(identity.nativePath())) {
                throw new IllegalArgumentException("release packages must have unique canonical identities");
            }
            if (!identity.architecture().equals("any") && !architectures.contains(identity.architecture())) {
                throw new IllegalArgumentException("package architecture is not configured for this release");
            }
            expectedAssets.add(identity.nativePath());
            requireAsset(assetsByPath, identity.nativePath(), releasePackage.digest(), releasePackage.size());
            NativePath signaturePath = signaturePath(identity.nativePath());
            if (signingPolicy == RepositorySigningPolicy.SERVER) {
                PacmanReleaseAsset signature = releasePackage.signature().orElseThrow(() ->
                    new IllegalArgumentException("server-signed release package has no detached signature"));
                if (!releasePackage.signingGeneration().equals(signingGeneration)) {
                    throw new IllegalArgumentException("package signature uses another signing generation");
                }
                expectedAssets.add(signaturePath);
                requireAsset(assetsByPath, signaturePath, signature.digest(), signature.size());
            } else if (releasePackage.signature().isPresent()) {
                throw new IllegalArgumentException("unsigned release package must not carry a signature");
            }
        }
        for (String architecture : architectures) {
            NativePath database = new NativePath(List.of("os", architecture, repositoryId + ".db"));
            NativePath files = new NativePath(List.of("os", architecture, repositoryId + ".files"));
            expectedAssets.add(database);
            expectedAssets.add(files);
            requirePresent(assetsByPath, database);
            requirePresent(assetsByPath, files);
            if (signingPolicy == RepositorySigningPolicy.SERVER) {
                NativePath databaseSignature = signaturePath(database);
                NativePath filesSignature = signaturePath(files);
                expectedAssets.add(databaseSignature);
                expectedAssets.add(filesSignature);
                requirePresent(assetsByPath, databaseSignature);
                requirePresent(assetsByPath, filesSignature);
            }
        }
        if (!assetsByPath.keySet().equals(expectedAssets)) {
            throw new IllegalArgumentException("release assets do not exactly match the complete Pacman release");
        }
    }

    public Optional<PacmanReleaseAsset> assetAt(NativePath path) {
        return assets.stream().filter(asset -> asset.path().equals(path)).findFirst();
    }

    private static void requireAsset(Map<NativePath, PacmanReleaseAsset> assets, NativePath path,
            Digest digest, long expectedSize) {
        PacmanReleaseAsset asset = assets.get(path);
        if (asset == null || !asset.digest().equals(digest)
                || (expectedSize >= 0L && asset.size() != expectedSize)) {
            throw new IllegalArgumentException("release package asset does not match its immutable document");
        }
    }

    private static void requirePresent(Map<NativePath, PacmanReleaseAsset> assets, NativePath path) {
        if (!assets.containsKey(path)) {
            throw new IllegalArgumentException("release metadata asset is absent: " + path);
        }
    }

    private static NativePath signaturePath(NativePath path) {
        List<String> segments = new java.util.ArrayList<>(path.segments());
        int last = segments.size() - 1;
        segments.set(last, segments.get(last) + ".sig");
        return new NativePath(segments);
    }
}
