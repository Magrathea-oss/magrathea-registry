package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.PacmanArchitectureMetadata;
import dev.magrathea.registry.repositoryapplication.PacmanCurrentRelease;
import dev.magrathea.registry.repositoryapplication.PacmanDetachedSignature;
import dev.magrathea.registry.repositoryapplication.PacmanGeneratedMetadata;
import dev.magrathea.registry.repositoryapplication.PacmanMetadataGenerationUnavailableException;
import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;
import dev.magrathea.registry.repositoryapplication.PacmanPackageInspector;
import dev.magrathea.registry.repositoryapplication.PacmanPackageInvalidException;
import dev.magrathea.registry.repositoryapplication.PacmanSigningAuthority;
import dev.magrathea.registry.repositoryapplication.PacmanPackageSource;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseAsset;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidate;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateConflictException;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateReservation;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateStore;
import dev.magrathea.registry.repositoryapplication.PacmanReleasePackage;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSet;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSetStore;
import dev.magrathea.registry.repositoryapplication.PacmanRepositoryMetadataGenerator;
import dev.magrathea.registry.repositoryapplication.PacmanSigningUnavailableException;
import dev.magrathea.registry.repositoryapplication.ReferenceExistsException;
import dev.magrathea.registry.repositoryapplication.RepositorySigningPolicy;
import dev.magrathea.registry.repositoryapplication.UploadStaging;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Application use case for complete, server-managed Pacman release publication (REQ-PAC-001).
 * The package-only request is bounded and staged, its identity is inspected from {@code .PKGINFO},
 * and the immutable candidate is retained before any signing or metadata operation. All package,
 * database, file-list and signature Blobs are prepared before one expected-revision current-pointer
 * switch makes the complete release visible.
 */
public final class PacmanPublicationService {

    private final RepositoryRegistry registry;
    private final UploadStaging staging;
    private final PacmanPackageInspector packageInspector;
    private final DigestCalculator digestCalculator;
    private final BlobStore blobStore;
    private final PacmanReleaseCandidateStore releaseCandidateStore;
    private final PacmanSigningAuthority signingAuthority;
    private final PacmanRepositoryMetadataGenerator metadataGenerator;
    private final PacmanReleaseSetStore releaseSetStore;
    private final List<String> supportedArchitectures;
    private final long maxUploadSize;

    public PacmanPublicationService(RepositoryRegistry registry, UploadStaging staging,
            PacmanPackageInspector packageInspector, DigestCalculator digestCalculator,
            BlobStore blobStore, PacmanReleaseCandidateStore releaseCandidateStore,
            PacmanSigningAuthority signingAuthority, PacmanRepositoryMetadataGenerator metadataGenerator,
            PacmanReleaseSetStore releaseSetStore, List<String> supportedArchitectures,
            long maxUploadSize) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.staging = Objects.requireNonNull(staging, "staging");
        this.packageInspector = Objects.requireNonNull(packageInspector, "packageInspector");
        this.digestCalculator = Objects.requireNonNull(digestCalculator, "digestCalculator");
        this.blobStore = Objects.requireNonNull(blobStore, "blobStore");
        this.releaseCandidateStore = Objects.requireNonNull(releaseCandidateStore, "releaseCandidateStore");
        this.signingAuthority = Objects.requireNonNull(signingAuthority, "signingAuthority");
        this.metadataGenerator = Objects.requireNonNull(metadataGenerator, "metadataGenerator");
        this.releaseSetStore = Objects.requireNonNull(releaseSetStore, "releaseSetStore");
        List<String> configuredArchitectures = List.copyOf(Objects.requireNonNull(
            supportedArchitectures, "supportedArchitectures"));
        if (configuredArchitectures.isEmpty()
                || new HashSet<>(configuredArchitectures).size() != configuredArchitectures.size()
                || configuredArchitectures.stream().anyMatch(value -> value.isBlank()
                    || value.length() > 255 || value.equals("any") || value.equals(".") || value.equals("..")
                    || value.contains("/") || value.contains("\\")
                    || value.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("supported Pacman client architectures must be non-empty and unique");
        }
        this.supportedArchitectures = configuredArchitectures.stream().sorted().toList();
        if (maxUploadSize < 0L) {
            throw new IllegalArgumentException("maxUploadSize must not be negative");
        }
        this.maxUploadSize = maxUploadSize;
    }

    /** Publishes one package and completes only after the complete release set becomes current. */
    public Mono<Void> publishPackageOnly(String repositoryId, Flux<ByteBuffer> content,
            long declaredSize) {
        return Mono.defer(() -> {
            Repository repository = requireHosted(repositoryId);
            if (declaredSize > maxUploadSize) {
                return Mono.error(new ArtifactTooLargeException(declaredSize, maxUploadSize));
            }
            return Mono.usingWhen(
                createStagingResource(),
                id -> stageAndPublish(repository, id, content),
                this::discard,
                (id, failure) -> discard(id),
                this::discard);
        });
    }

    private Mono<Void> stageAndPublish(Repository repository, String stagingId,
            Flux<ByteBuffer> content) {
        String repositoryId = repository.id();
        Flux<ByteBuffer> bounded = UploadCapacity.limit(content, maxUploadSize, maxUploadSize);
        return staging.appendStream(stagingId, bounded)
            .then(digestCalculator.computeStreamed(staging.content(stagingId)))
            .flatMap(digest -> packageInspector.inspect(staging.content(stagingId))
                .onErrorMap(PacmanPackageInvalidException.class,
                    failure -> new PacmanPackageInvalidException(failure.getMessage(), digest, failure))
                .flatMap(identity -> Mono.usingWhen(
                    releaseCandidateStore.reserve(repositoryId, identity),
                    reservation -> persistReleaseCandidate(stagingId, identity, digest, reservation),
                    PacmanReleaseCandidateReservation::release,
                    (reservation, failure) -> reservation.release(),
                    PacmanReleaseCandidateReservation::release)
                    .flatMap(candidate -> publishCandidate(repository, candidate))));
    }

    private Mono<PacmanReleaseCandidate> persistReleaseCandidate(String stagingId,
            PacmanPackageIdentity identity, Digest packageDigest,
            PacmanReleaseCandidateReservation reservation) {
        return reservation.findPackage()
            .flatMap(existing -> {
                if (existing.packageDigest().equals(packageDigest)) {
                    return Mono.just(existing);
                }
                return Mono.error(new PacmanReleaseCandidateConflictException(existing, packageDigest));
            })
            .switchIfEmpty(Mono.defer(() -> persistNewPackage(stagingId, identity,
                packageDigest, reservation)));
    }

    private Mono<PacmanReleaseCandidate> persistNewPackage(String stagingId,
            PacmanPackageIdentity identity, Digest packageDigest,
            PacmanReleaseCandidateReservation reservation) {
        return blobStore.storeStreamed(staging.content(stagingId))
            .flatMap(storedDigest -> {
                if (!storedDigest.equals(packageDigest)) {
                    return Mono.error(new IllegalStateException(
                        "stored package Digest differs from the computed package Digest"));
                }
                return Mono.fromCallable(() -> new PacmanReleaseCandidate(storedDigest, identity,
                    staging.size(stagingId)))
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMap(reservation::record);
            });
    }

    private Mono<Void> publishCandidate(Repository repository, PacmanReleaseCandidate candidate) {
        return releaseSetStore.current(repository.id())
            .flatMap(current -> {
                Optional<PacmanReleasePackage> currentPackage = currentPackage(candidate, current);
                if (currentPackage.isPresent()
                        && !currentPackage.orElseThrow().digest().equals(candidate.packageDigest())) {
                    PacmanReleasePackage existing = currentPackage.orElseThrow();
                    return Mono.error(new PacmanReleaseCandidateConflictException(
                        new PacmanReleaseCandidate(existing.digest(), existing.identity(), existing.size()),
                        candidate.packageDigest()));
                }
                if (currentPackage.isPresent() && candidateAlreadyCurrent(repository, current)) {
                    return Mono.empty();
                }
                Optional<Digest> expectedRevision = current.map(PacmanCurrentRelease::revision);
                return preparePackages(repository, candidate, current, currentPackage.isPresent())
                    .flatMap(plan -> generateAndSwitch(repository, candidate, expectedRevision, plan));
            });
    }

    private Optional<PacmanReleasePackage> currentPackage(PacmanReleaseCandidate candidate,
            Optional<PacmanCurrentRelease> current) {
        return current.flatMap(release -> release.releaseSet().packages().stream()
            .filter(item -> item.identity().equals(candidate.packageIdentity())).findFirst());
    }

    private boolean candidateAlreadyCurrent(Repository repository,
            Optional<PacmanCurrentRelease> current) {
        PacmanReleaseSet releaseSet = current.orElseThrow().releaseSet();
        return releaseSet.signingPolicy() == repository.signingPolicy()
            && releaseSet.architectures().equals(supportedArchitectures);
    }

    private Mono<PreparedPackages> preparePackages(Repository repository,
            PacmanReleaseCandidate candidate, Optional<PacmanCurrentRelease> current,
            boolean candidateAlreadyIncluded) {
        List<PacmanReleasePackage> existing = current.map(release -> release.releaseSet().packages())
            .orElseGet(List::of);
        if (repository.signingPolicy() == RepositorySigningPolicy.DISABLED) {
            List<PacmanReleasePackage> unsigned = existing.stream()
                .map(item -> new PacmanReleasePackage(item.identity(), item.digest(), item.size(),
                    Optional.empty(), ""))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            if (!candidateAlreadyIncluded) {
                unsigned.add(new PacmanReleasePackage(candidate.packageIdentity(), candidate.packageDigest(),
                    candidate.packageSize(), Optional.empty(), ""));
            }
            return Mono.just(prepared(unsigned, ""));
        }

        if (candidateAlreadyIncluded && current.isPresent()
                && current.orElseThrow().releaseSet().signingPolicy() == RepositorySigningPolicy.SERVER) {
            PacmanReleaseSet releaseSet = current.orElseThrow().releaseSet();
            return Mono.just(prepared(existing, releaseSet.signingGeneration()));
        }

        PacmanReleasePackage existingCandidate = currentPackage(candidate, current).orElse(null);
        PacmanPackageIdentity anchorIdentity = candidateAlreadyIncluded
            ? existingCandidate.identity() : candidate.packageIdentity();
        Digest anchorDigest = candidateAlreadyIncluded ? existingCandidate.digest() : candidate.packageDigest();
        long anchorSize = candidateAlreadyIncluded ? existingCandidate.size() : candidate.packageSize();
        return signPackage(repository.id(), candidate, anchorIdentity, anchorDigest, anchorSize, null)
            .flatMap(signedAnchor -> {
                String generation = signedAnchor.signingGeneration();
                Mono<List<PacmanReleasePackage>> signedPackages;
                if (current.isPresent()
                        && current.orElseThrow().releaseSet().signingPolicy() == RepositorySigningPolicy.SERVER) {
                    if (!current.orElseThrow().releaseSet().signingGeneration().equals(generation)) {
                        return Mono.error(new PacmanSigningGenerationChangedException(repository.id()));
                    }
                    signedPackages = Mono.just(existing);
                } else {
                    signedPackages = Flux.fromIterable(existing)
                        .concatMap(item -> {
                            if (candidateAlreadyIncluded
                                    && item.identity().equals(candidate.packageIdentity())) {
                                return Mono.just(new PacmanReleasePackage(item.identity(), item.digest(),
                                    item.size(), Optional.of(signedAnchor.asset()), generation));
                            }
                            return signPackage(repository.id(), candidate,
                                    item.identity(), item.digest(), item.size(), generation)
                                .map(signature -> new PacmanReleasePackage(item.identity(), item.digest(),
                                    item.size(), Optional.of(signature.asset()), signature.signingGeneration()));
                        })
                        .collectList();
                }
                return signedPackages.map(items -> {
                    List<PacmanReleasePackage> packages = new ArrayList<>(items);
                    if (candidateAlreadyIncluded) {
                        int index = indexOfIdentity(packages, candidate.packageIdentity());
                        packages.set(index, new PacmanReleasePackage(candidate.packageIdentity(),
                            candidate.packageDigest(), candidate.packageSize(),
                            Optional.of(signedAnchor.asset()), generation));
                    } else {
                        packages.add(new PacmanReleasePackage(candidate.packageIdentity(),
                            candidate.packageDigest(), candidate.packageSize(),
                            Optional.of(signedAnchor.asset()), generation));
                    }
                    return prepared(packages, generation);
                });
            });
    }

    private PreparedPackages prepared(List<PacmanReleasePackage> packages, String signingGeneration) {
        List<PacmanReleasePackage> ordered = packages.stream()
            .sorted(Comparator.comparing(item -> item.identity().nativePath().toString()))
            .toList();
        List<PacmanPackageSource> sources = ordered.stream()
            .map(item -> new PacmanPackageSource(item.identity(), item.digest(), item.size(),
                blobStore.readStream(item.digest(), 0L, item.size())))
            .toList();
        return new PreparedPackages(ordered, sources, signingGeneration);
    }

    private int indexOfIdentity(List<PacmanReleasePackage> packages, PacmanPackageIdentity identity) {
        for (int index = 0; index < packages.size(); index++) {
            if (packages.get(index).identity().equals(identity)) {
                return index;
            }
        }
        throw new IllegalStateException("current release omitted the candidate package identity");
    }

    private Mono<SignedPackage> signPackage(String repositoryId, PacmanReleaseCandidate candidate,
            PacmanPackageIdentity identity, Digest digest, long size, String expectedGeneration) {
        return signingAuthority.signDetached(repositoryId, blobStore.readStream(digest, 0L, size))
            .onErrorMap(PacmanSigningUnavailableException.class,
                failure -> new PacmanPublicationSigningUnavailableException(candidate, failure))
            .flatMap(signature -> {
                if (expectedGeneration != null && !expectedGeneration.equals(signature.keyGeneration())) {
                    return Mono.error(new PacmanSigningGenerationChangedException(repositoryId));
                }
                return storeSignature(identity.nativePath(), signature)
                    .map(asset -> new SignedPackage(asset, signature.keyGeneration()));
            });
    }

    private Mono<PacmanReleaseAsset> storeSignature(NativePath sourcePath,
            PacmanDetachedSignature signature) {
        byte[] bytes = signature.content();
        return digestCalculator.compute(bytes)
            .flatMap(digest -> blobStore.store(digest, bytes)
                .thenReturn(new PacmanReleaseAsset(signaturePath(sourcePath), digest, bytes.length)));
    }

    private Mono<Void> generateAndSwitch(Repository repository, PacmanReleaseCandidate candidate,
            Optional<Digest> expectedRevision, PreparedPackages plan) {
        String repositoryId = repository.id();
        return metadataGenerator.generate(repositoryId, repositoryId,
                supportedArchitectures, plan.sources())
            .flatMap(generated -> Mono.usingWhen(
                Mono.just(generated),
                metadata -> storeMetadataAssets(repository, candidate, plan.signingGeneration(), metadata)
                    .flatMap(metadataAssets -> {
                        List<PacmanReleaseAsset> assets = new ArrayList<>();
                        for (PacmanReleasePackage item : plan.packages()) {
                            assets.add(new PacmanReleaseAsset(item.identity().nativePath(),
                                item.digest(), item.size()));
                            item.signature().ifPresent(assets::add);
                        }
                        assets.addAll(metadataAssets);
                        PacmanReleaseSet releaseSet = new PacmanReleaseSet(repositoryId,
                            UUID.randomUUID().toString(), expectedRevision, repository.signingPolicy(),
                            plan.signingGeneration(), supportedArchitectures, plan.packages(), assets);
                        return releaseSetStore.publishConditional(repositoryId, expectedRevision, releaseSet)
                            .onErrorMap(ReferenceExistsException.class,
                                failure -> new PacmanPublicationConflictException(repositoryId))
                            .then();
                    }),
                PacmanGeneratedMetadata::cleanup,
                (metadata, failure) -> metadata.cleanup(),
                PacmanGeneratedMetadata::cleanup));
    }

    private Mono<List<PacmanReleaseAsset>> storeMetadataAssets(Repository repository,
            PacmanReleaseCandidate candidate, String signingGeneration,
            PacmanGeneratedMetadata generated) {
        List<String> generatedArchitectures = generated.architectures().stream()
            .map(PacmanArchitectureMetadata::architecture).toList();
        if (generatedArchitectures.size() != supportedArchitectures.size()
                || new HashSet<>(generatedArchitectures).size() != generatedArchitectures.size()
                || !new HashSet<>(generatedArchitectures).equals(new HashSet<>(supportedArchitectures))) {
            return Mono.error(new PacmanMetadataGenerationUnavailableException(repository.id()));
        }
        return Flux.fromIterable(generated.architectures())
            .concatMap(metadata -> storeArchitectureMetadata(repository, candidate,
                signingGeneration, metadata))
            .collectList()
            .map(groups -> groups.stream().flatMap(List::stream).toList());
    }

    private Mono<List<PacmanReleaseAsset>> storeArchitectureMetadata(Repository repository,
            PacmanReleaseCandidate candidate, String signingGeneration,
            PacmanArchitectureMetadata metadata) {
        NativePath databasePath = new NativePath(List.of("os", metadata.architecture(), repository.id() + ".db"));
        NativePath filesPath = new NativePath(List.of("os", metadata.architecture(), repository.id() + ".files"));
        return storeMetadataArtifact(repository, candidate, signingGeneration, databasePath,
                metadata.database(), metadata.databaseSize())
            .flatMap(databaseAssets -> storeMetadataArtifact(repository, candidate, signingGeneration,
                    filesPath, metadata.fileListing(), metadata.fileListingSize())
                .map(fileAssets -> {
                    List<PacmanReleaseAsset> result = new ArrayList<>(databaseAssets);
                    result.addAll(fileAssets);
                    return List.copyOf(result);
                }));
    }

    private Mono<List<PacmanReleaseAsset>> storeMetadataArtifact(Repository repository,
            PacmanReleaseCandidate candidate, String signingGeneration, NativePath path,
            Flux<ByteBuffer> content, long expectedSize) {
        return blobStore.storeStreamed(content)
            .flatMap(digest -> blobStore.size(digest)
                .flatMap(actualSize -> {
                    if (actualSize != expectedSize) {
                        return Mono.error(new PacmanMetadataGenerationUnavailableException(repository.id()));
                    }
                    PacmanReleaseAsset metadataAsset = new PacmanReleaseAsset(path, digest, actualSize);
                    if (repository.signingPolicy() == RepositorySigningPolicy.DISABLED) {
                        return Mono.just(List.of(metadataAsset));
                    }
                    return signingAuthority.signDetached(repository.id(),
                            blobStore.readStream(digest, 0L, actualSize))
                        .onErrorMap(PacmanSigningUnavailableException.class,
                            failure -> new PacmanPublicationSigningUnavailableException(candidate, failure))
                        .flatMap(signature -> {
                            if (!signingGeneration.equals(signature.keyGeneration())) {
                                return Mono.error(new PacmanSigningGenerationChangedException(repository.id()));
                            }
                            return storeSignature(path, signature)
                                .map(signatureAsset -> List.of(metadataAsset, signatureAsset));
                        });
                }));
    }

    private NativePath signaturePath(NativePath sourcePath) {
        List<String> segments = new ArrayList<>(sourcePath.segments());
        int last = segments.size() - 1;
        segments.set(last, segments.get(last) + ".sig");
        return new NativePath(segments);
    }

    private Mono<String> createStagingResource() {
        return Mono.fromCallable(() -> {
            String id = UUID.randomUUID().toString();
            staging.create(id);
            return id;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private Mono<Void> discard(String stagingId) {
        return Mono.fromRunnable(() -> staging.discard(stagingId))
            .subscribeOn(Schedulers.boundedElastic())
            .then();
    }

    private Repository requireHosted(String repositoryId) {
        Repository repository = registry.find(repositoryId)
            .orElseThrow(() -> new RepositoryNotFoundException(repositoryId));
        if (!(repository.kind() instanceof RepositoryKind.Hosted)) {
            throw new UnsupportedRepositoryKindException(repositoryId, repository.kind());
        }
        return repository;
    }

    private record SignedPackage(PacmanReleaseAsset asset, String signingGeneration) { }

    private record PreparedPackages(List<PacmanReleasePackage> packages,
            List<PacmanPackageSource> sources, String signingGeneration) { }
}
