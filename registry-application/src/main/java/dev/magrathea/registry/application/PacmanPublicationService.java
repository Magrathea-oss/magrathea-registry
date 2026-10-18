package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;
import dev.magrathea.registry.repositoryapplication.PacmanPackageInspector;
import dev.magrathea.registry.repositoryapplication.PacmanPackageInvalidException;
import dev.magrathea.registry.repositoryapplication.PacmanPackageSigner;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidate;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateConflictException;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateReservation;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateStore;
import dev.magrathea.registry.repositoryapplication.PacmanSigningUnavailableException;
import dev.magrathea.registry.repositoryapplication.RepositorySigningPolicy;
import dev.magrathea.registry.repositoryapplication.UploadStaging;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.UUID;

/**
 * Application boundary for incremental server-managed Pacman publication (REQ-PAC-001).
 *
 * <p>A package-only request for a server-signing Repository is bounded, staged outside
 * the heap, reduced to a Registry-computed Digest, inspected through {@link PacmanPackageInspector},
 * and offered to the configured {@link PacmanPackageSigner}. Identity, Digest and Native Path
 * come from the staged bytes; the HTTP filename does not participate.
 * A malformed archive is rejected without retaining its content. An inspected package is
 * retained as an immutable {@link PacmanReleaseCandidate} before signing; a later signing
 * failure preserves that candidate and removes only transient staging. The same identity with
 * a different Digest is rejected by {@link PacmanReleaseCandidateConflictException} before any
 * new package content is persisted. No release reference, database, file list or current
 * pointer becomes visible through candidate retention.</p>
 *
 * <p>A successful signature still cannot report publication success: database/file-list
 * generation, immutable release-set persistence and the conditional
 * current-pointer switch are later slices. Until they exist this service fails with
 * {@link PacmanPublicationNotImplementedException} after signing, preserving the ADR 013
 * atomic-publication boundary.</p>
 */
public final class PacmanPublicationService {

    private final RepositoryRegistry registry;
    private final UploadStaging staging;
    private final PacmanPackageInspector packageInspector;
    private final DigestCalculator digestCalculator;
    private final BlobStore blobStore;
    private final PacmanReleaseCandidateStore releaseCandidateStore;
    private final PacmanPackageSigner packageSigner;
    private final long maxUploadSize;

    public PacmanPublicationService(RepositoryRegistry registry, UploadStaging staging,
            PacmanPackageInspector packageInspector, DigestCalculator digestCalculator,
            BlobStore blobStore, PacmanReleaseCandidateStore releaseCandidateStore,
            PacmanPackageSigner packageSigner, long maxUploadSize) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.staging = Objects.requireNonNull(staging, "staging");
        this.packageInspector = Objects.requireNonNull(packageInspector, "packageInspector");
        this.digestCalculator = Objects.requireNonNull(digestCalculator, "digestCalculator");
        this.blobStore = Objects.requireNonNull(blobStore, "blobStore");
        this.releaseCandidateStore = Objects.requireNonNull(releaseCandidateStore, "releaseCandidateStore");
        this.packageSigner = Objects.requireNonNull(packageSigner, "packageSigner");
        if (maxUploadSize < 0L) {
            throw new IllegalArgumentException("maxUploadSize must not be negative");
        }
        this.maxUploadSize = maxUploadSize;
    }

    /**
     * Attempts the signing phase of a package-only publication without making any
     * release content visible.
     *
     * @param repositoryId concrete hosted Repository id
     * @param content streamed package candidate
     * @param declaredSize request Content-Length, or a negative value when absent
     * @return completion only after a complete release is eventually published; the
     *         current implementation always terminates with a typed failure. An inspected
     *         package retains its immutable release candidate even when signing fails.
     */
    public Mono<Void> publishPackageOnly(String repositoryId, Flux<ByteBuffer> content,
            long declaredSize) {
        return Mono.defer(() -> {
            Repository repository = requireHosted(repositoryId);
            if (repository.signingPolicy() == RepositorySigningPolicy.DISABLED) {
                return Mono.error(new PacmanPublicationNotImplementedException(
                    "unsigned server-managed Pacman publication is not implemented"));
            }
            if (declaredSize > maxUploadSize) {
                return Mono.error(new ArtifactTooLargeException(declaredSize, maxUploadSize));
            }
            return Mono.usingWhen(
                createStagingResource(),
                id -> stageAndSign(repositoryId, id, content),
                this::discard,
                (id, failure) -> discard(id),
                this::discard);
        });
    }

    private Mono<Void> stageAndSign(String repositoryId, String stagingId,
            Flux<ByteBuffer> content) {
        Flux<ByteBuffer> bounded = UploadCapacity.limit(content, maxUploadSize, maxUploadSize);
        return staging.appendStream(stagingId, bounded)
            .then(digestCalculator.computeStreamed(staging.content(stagingId)))
            .flatMap(digest -> packageInspector.inspect(staging.content(stagingId))
                .onErrorMap(PacmanPackageInvalidException.class,
                    failure -> new PacmanPackageInvalidException(
                        failure.getMessage(), digest, failure))
                .flatMap(identity -> Mono.usingWhen(
                    releaseCandidateStore.reserve(repositoryId, identity),
                    reservation -> persistReleaseCandidate(stagingId, identity, digest, reservation),
                    PacmanReleaseCandidateReservation::release,
                    (reservation, failure) -> reservation.release(),
                    PacmanReleaseCandidateReservation::release)
                    .flatMap(candidate -> signInspectedPackage(repositoryId, stagingId, candidate))));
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

    private Mono<Void> signInspectedPackage(String repositoryId, String stagingId,
            PacmanReleaseCandidate candidate) {
        return packageSigner.signPackage(repositoryId, staging.content(stagingId))
            .onErrorMap(PacmanSigningUnavailableException.class,
                failure -> new PacmanPublicationSigningUnavailableException(
                    candidate, failure))
            .flatMap(ignored -> Mono.error(new PacmanPublicationNotImplementedException(
                "Pacman release generation and atomic publication are not implemented")));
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
}
