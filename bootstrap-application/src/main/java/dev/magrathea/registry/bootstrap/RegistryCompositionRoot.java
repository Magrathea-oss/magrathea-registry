package dev.magrathea.registry.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.magrathea.registry.api.adapter.DistributionMirrorController;
import dev.magrathea.registry.api.adapter.HostedArtifactController;
import dev.magrathea.registry.api.adapter.PacmanPublicationController;
import dev.magrathea.registry.api.adapter.ProfileCompilationController;
import dev.magrathea.registry.api.adapter.RegistryV2Controller;
import dev.magrathea.registry.api.adapter.RevisionResolveController;
import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.PacmanDistributionService;
import dev.magrathea.registry.application.PacmanPublicationService;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.RegistryV2Service;
import dev.magrathea.registry.application.RegistryV2UploadSessionStore;
import dev.magrathea.registry.application.RepositoryRegistry;
import dev.magrathea.registry.infrastructure.FilesystemBlobStore;
import dev.magrathea.registry.infrastructure.FilesystemPacmanPackageInspector;
import dev.magrathea.registry.infrastructure.FilesystemPacmanReleaseCandidateStore;
import dev.magrathea.registry.infrastructure.FilesystemPacmanReleaseSetStore;
import dev.magrathea.registry.infrastructure.FilesystemReferenceStore;
import dev.magrathea.registry.infrastructure.GpgPacmanSigningAuthority;
import dev.magrathea.registry.infrastructure.RepoAddPacmanRepositoryMetadataGenerator;
import dev.magrathea.registry.infrastructure.FilesystemUploadStaging;
import dev.magrathea.registry.infrastructure.JacksonAlevelMetadataGenerator;
import dev.magrathea.registry.infrastructure.Sha256ChecksumSidecarGenerator;
import dev.magrathea.registry.infrastructure.Sha256Digest;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.infrastructure.UnavailablePacmanSigningAuthority;
import dev.magrathea.registry.repositoryapplication.AlevelMetadataGenerator;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.ChecksumSidecarGenerator;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.PacmanPackageInspector;
import dev.magrathea.registry.repositoryapplication.PacmanSigningAuthority;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateStore;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSetStore;
import dev.magrathea.registry.repositoryapplication.PacmanRepositoryMetadataGenerator;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import dev.magrathea.registry.repositoryapplication.UploadStaging;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * Composition root wiring for the Magrathea Registry Spring Boot application.
 *
 * <p>Declares the infrastructure adapters (SnakeYaml {@link ProfileYamlParser},
 * SHA-256 {@link DigestCalculator}, the digest-addressed {@link BlobStore}, the
 * durable {@link ReferenceStore}, the Pacman package inspector, the immutable Pacman
 * release candidate store, and the wire-format sidecar/metadata generators),
 * the application use cases ({@link ProfileCompilationService},
 * {@link RepositoryRegistry}, {@link HostedArtifactService}, and
 * {@link PacmanPublicationService}), and the inbound HTTP adapters
 * ({@link ProfileCompilationController}, {@link HostedArtifactController}, and
 * {@link PacmanPublicationController}). Controllers depend on application ports,
 * never on concrete infrastructure, so the infrastructure choice stays at the
 * composition root. No domain logic here.</p>
 */
@Configuration
public class RegistryCompositionRoot {

    @Bean
    ProfileYamlParser profileYamlParser() {
        return new SnakeYamlProfileParser();
    }

    @Bean
    DigestCalculator digestCalculator() {
        return new Sha256Digest();
    }

    @Bean(destroyMethod = "close")
    BlobStore blobStore(@Value("${registry.data-dir:registry-data}") String dataDir) {
        return new FilesystemBlobStore(Path.of(dataDir));
    }

    @Bean(destroyMethod = "close")
    ReferenceStore referenceStore(@Value("${registry.data-dir:registry-data}") String dataDir) {
        return new FilesystemReferenceStore(Path.of(dataDir));
    }

    @Bean
    ChecksumSidecarGenerator checksumSidecarGenerator() {
        return new Sha256ChecksumSidecarGenerator();
    }

    @Bean
    AlevelMetadataGenerator aLevelMetadataGenerator() {
        return new JacksonAlevelMetadataGenerator();
    }

    @Bean
    ProfileCompilationService profileCompilationService() {
        return new ProfileCompilationService();
    }

    /**
     * Mounts the repositories instantiated from the bundled Concrete Profiles.
     *
     * <p>Thin wiring bean: delegates the whole bundled-profile scan, one-shot
     * compilation, and mount into the {@link RepositoryRegistry} to the
     * {@link BundledRepositoryComposer}. Abstract behavior profiles are
     * validated but never mounted; the composer reports the mounted repositories
     * in one INFO line and treats a rejected bundled profile set (inheritance
     * cycle) as an expected, fail-fast configuration error (ERROR log, exit
     * code 1, no bare stack dump). No domain logic here, only delegation.</p>
     *
     * <p>Runtime boundary: the single {@code block()} of the composition wait
     * lives inside {@link BundledRepositoryComposer} — this bean is constructed
     * once during context refresh, never inside a reactive request chain.</p>
     */
    @Bean
    RepositoryRegistry repositoryRegistry(ProfileYamlParser parser, ProfileCompilationService service) {
        return new BundledRepositoryComposer(parser, service).composeRepositoryRegistry();
    }

    @Bean
    HostedArtifactService hostedArtifactService(
            RepositoryRegistry registry, BlobStore blobStore, ReferenceStore referenceStore,
            DigestCalculator digestCalculator, ChecksumSidecarGenerator sidecarGenerator,
            AlevelMetadataGenerator metadataGenerator,
            @Value("${registry.upload.max-size:17179869184}") long maxUploadSize) {
        return new HostedArtifactService(registry, blobStore, referenceStore,
            digestCalculator, sidecarGenerator, metadataGenerator, maxUploadSize);
    }

    @Bean
    ProfileCompilationController profileCompilationController(
            ProfileYamlParser parser, ProfileCompilationService service) {
        return new ProfileCompilationController(parser, service);
    }

    @Bean
    HostedArtifactController hostedArtifactController(HostedArtifactService service, ObjectMapper json) {
        return new HostedArtifactController(service, json);
    }

    @Bean
    PacmanDistributionService pacmanDistributionService(HostedArtifactService hostedArtifactService,
            PacmanReleaseSetStore releaseSets, BlobStore blobs) {
        return new PacmanDistributionService(hostedArtifactService, releaseSets, blobs);
    }

    @Bean
    DistributionMirrorController distributionMirrorController(PacmanDistributionService service,
            ObjectMapper json) {
        return new DistributionMirrorController(service, json);
    }

    @Bean
    RevisionResolveController revisionResolveController(HostedArtifactService service, ObjectMapper json) {
        return new RevisionResolveController(service, json);
    }

    @Bean
    PacmanPackageInspector pacmanPackageInspector(
            @Value("${registry.data-dir:registry-data}") String dataDir) {
        return new FilesystemPacmanPackageInspector(Path.of(dataDir));
    }

    @Bean
    PacmanReleaseSetStore pacmanReleaseSetStore(BlobStore blobs, ReferenceStore references,
            DigestCalculator digests, ObjectMapper json,
            @Value("${registry.pacman.release-set.max-document-bytes:16777216}") int maximumDocumentBytes) {
        return new FilesystemPacmanReleaseSetStore(blobs, references, digests, json, maximumDocumentBytes);
    }

    @Bean
    PacmanRepositoryMetadataGenerator pacmanRepositoryMetadataGenerator(
            DigestCalculator digestCalculator,
            @Value("${registry.data-dir:registry-data}") String dataDir,
            @Value("${registry.pacman.repo-add.executable:repo-add}") String executable,
            @Value("${registry.pacman.metadata.max-package-count:10000}") int maximumPackageCount,
            @Value("${registry.pacman.metadata.max-input-bytes:17179869184}") long maximumInputBytes,
            @Value("${registry.pacman.metadata.max-document-bytes:268435456}") long maximumMetadataBytes,
            @Value("${registry.pacman.metadata.timeout:PT15M}") Duration processTimeout) {
        return new RepoAddPacmanRepositoryMetadataGenerator(Path.of(dataDir), executable,
            maximumPackageCount, maximumInputBytes, maximumMetadataBytes, processTimeout, digestCalculator);
    }

    @Bean
    PacmanSigningAuthority pacmanSigningAuthority(
            @Value("${registry.pacman.signing.gpg.executable:gpg}") String executable,
            @Value("${registry.pacman.signing.gpg.home:}") String home,
            @Value("${registry.pacman.signing.gpg.key-id:}") String keyId,
            @Value("${registry.pacman.signing.gpg.timeout:PT15M}") Duration signingTimeout,
            @Value("${registry.data-dir:registry-data}") String dataDir) {
        if (home.isBlank() || keyId.isBlank()) {
            return new UnavailablePacmanSigningAuthority();
        }
        Path dataRoot = Path.of(dataDir).toAbsolutePath().normalize();
        Path keyring = Path.of(home).toAbsolutePath().normalize();
        if (keyring.startsWith(dataRoot)) {
            throw new IllegalArgumentException("GPG keyring must be outside registry.data-dir");
        }
        try {
            if (resolveWithExistingAncestor(keyring)
                    .startsWith(resolveWithExistingAncestor(dataRoot))) {
                throw new IllegalArgumentException("GPG keyring must be outside registry.data-dir");
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("configured GPG keyring path cannot be validated", failure);
        }
        return new GpgPacmanSigningAuthority(executable, keyring, keyId, signingTimeout);
    }

    private List<String> parseSupportedArchitectures(String configured) {
        if (configured == null) {
            throw new IllegalArgumentException("supported Pacman architectures must be configured");
        }
        return Arrays.stream(configured.split(",", -1)).map(String::trim).toList();
    }

    private Path resolveWithExistingAncestor(Path path) throws IOException {
        Path ancestor = path;
        while (ancestor != null && !Files.exists(ancestor)) {
            ancestor = ancestor.getParent();
        }
        if (ancestor == null) {
            return path;
        }
        return ancestor.toRealPath().resolve(ancestor.relativize(path)).normalize();
    }

    @Bean
    PacmanReleaseCandidateStore pacmanReleaseCandidateStore(
            @Value("${registry.data-dir:registry-data}") String dataDir,
            @Value("${registry.pacman.legacy-candidate-repository-id:}") String legacyRepositoryId) {
        return new FilesystemPacmanReleaseCandidateStore(Path.of(dataDir), legacyRepositoryId);
    }

    @Bean
    PacmanPublicationService pacmanPublicationService(
            RepositoryRegistry registry, UploadStaging staging, PacmanPackageInspector inspector,
            DigestCalculator digestCalculator, BlobStore blobStore,
            PacmanReleaseCandidateStore releaseCandidateStore, PacmanSigningAuthority signer,
            PacmanRepositoryMetadataGenerator metadataGenerator, PacmanReleaseSetStore releaseSetStore,
            @Value("${registry.pacman.supported-architectures:x86_64}") String supportedArchitectures,
            @Value("${registry.upload.max-size:17179869184}") long maxUploadSize) {
        return new PacmanPublicationService(registry, staging, inspector, digestCalculator,
            blobStore, releaseCandidateStore, signer, metadataGenerator, releaseSetStore,
            parseSupportedArchitectures(supportedArchitectures), maxUploadSize);
    }

    @Bean
    PacmanPublicationController pacmanPublicationController(PacmanPublicationService service) {
        return new PacmanPublicationController(service);
    }

    @Bean
    RegistryV2Service registryV2Service(RepositoryRegistry registry, BlobStore blobStore,
            ReferenceStore referenceStore, DigestCalculator digestCalculator,
            RegistryV2UploadSessionStore sessionStore,
            @Value("${registry.upload.max-size:17179869184}") long maxUploadSize) {
        return new RegistryV2Service(registry, blobStore, referenceStore, digestCalculator, sessionStore,
            maxUploadSize);
    }

    @Bean(destroyMethod = "close")
    UploadStaging uploadStaging(@Value("${registry.data-dir:registry-data}") String dataDir) {
        return new FilesystemUploadStaging(Path.of(dataDir));
    }

    @Bean
    RegistryV2UploadSessionStore registryV2UploadSessionStore(UploadStaging staging,
            @Value("${registry.upload.session-idle-timeout:15m}") Duration sessionIdleTimeout) {
        return new RegistryV2UploadSessionStore(staging, sessionIdleTimeout);
    }

    @Bean
    RegistryV2Controller registryV2Controller(RegistryV2Service service,
            @Value("${registry.manifest.max-size:4194304}") long maxManifestSize) {
        return new RegistryV2Controller(service, maxManifestSize);
    }
}
