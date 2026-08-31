package dev.magrathea.registry.bootstrap;

import dev.magrathea.registry.api.adapter.HostedArtifactController;
import dev.magrathea.registry.api.adapter.ProfileCompilationController;
import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.ProfileCompilationResult;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.Repository;
import dev.magrathea.registry.application.RepositoryRegistry;
import dev.magrathea.registry.infrastructure.FilesystemBlobStore;
import dev.magrathea.registry.infrastructure.FilesystemReferenceStore;
import dev.magrathea.registry.infrastructure.JacksonAlevelMetadataGenerator;
import dev.magrathea.registry.infrastructure.Sha256ChecksumSidecarGenerator;
import dev.magrathea.registry.infrastructure.Sha256Digest;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.repositoryapplication.AlevelMetadataGenerator;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.ChecksumSidecarGenerator;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/**
 * Composition root wiring for the Magrathea Registry Spring Boot application.
 *
 * <p>Declares the infrastructure adapters (SnakeYaml {@link ProfileYamlParser},
 * SHA-256 {@link DigestCalculator}, the digest-addressed {@link BlobStore}, the
 * durable {@link ReferenceStore}, and the wire-format sidecar/metadata generators),
 * the application use cases ({@link ProfileCompilationService},
 * {@link RepositoryRegistry}, and {@link HostedArtifactService}), and the inbound
 * HTTP adapters ({@link ProfileCompilationController} and
 * {@link HostedArtifactController}). Controllers depend on application ports,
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

    @Bean
    BlobStore blobStore(@Value("${registry.data-dir:registry-data}") String dataDir) {
        return new FilesystemBlobStore(Path.of(dataDir));
    }

    @Bean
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
     * The abstract behavior profile and the concrete hosted repository are loaded
     * from the bundled resources and compiled; the concrete Repository is mounted
     * in the {@link RepositoryRegistry} that gates artifact storage.
     */
    @Bean
    RepositoryRegistry repositoryRegistry(
            @Value("${registry.hosted-repository:team-releases}") String hostedRepository,
            @Value("${registry.hosted-behavior-profile:maven-hosted}") String behaviorProfile,
            ProfileYamlParser parser, ProfileCompilationService service) {
        ProfileDocument behavior = parser.parse(resource(behaviorProfile)).block();
        ProfileDocument concrete = parser.parse(resource(hostedRepository)).block();
        List<ProfileCompilationResult> results =
            service.compile(List.of(behavior, concrete)).collectList().block();
        List<Repository> repositories = results.stream()
            .filter(r -> r instanceof ProfileCompilationResult.InstantiatedRepository)
            .map(r -> ((ProfileCompilationResult.InstantiatedRepository) r).repository())
            .toList();
        return new RepositoryRegistry(repositories);
    }

    @Bean
    HostedArtifactService hostedArtifactService(
            RepositoryRegistry registry, BlobStore blobStore, ReferenceStore referenceStore,
            DigestCalculator digestCalculator, ChecksumSidecarGenerator sidecarGenerator,
            AlevelMetadataGenerator metadataGenerator) {
        return new HostedArtifactService(registry, blobStore, referenceStore,
            digestCalculator, sidecarGenerator, metadataGenerator);
    }

    @Bean
    ProfileCompilationController profileCompilationController(
            ProfileYamlParser parser, ProfileCompilationService service) {
        return new ProfileCompilationController(parser, service);
    }

    @Bean
    HostedArtifactController hostedArtifactController(HostedArtifactService service) {
        return new HostedArtifactController(service);
    }

    private String resource(String id) {
        String path = "/profiles/" + id + ".yaml";
        try (InputStream in = RegistryCompositionRoot.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("bundled profile resource '" + path + "' not found");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read bundled profile resource '" + path + "'", e);
        }
    }
}
