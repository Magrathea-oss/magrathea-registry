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
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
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
     *
     * <p>The bundled abstract behavior profiles and concrete repository profiles
     * are discovered by scanning the classpath {@code /profiles/} directory for
     * {@code *.yaml} resources (package-manager-neutral: no profile id is named
     * in production logic), parsed, compiled once at startup, and every concrete
     * Repository is mounted in the {@link RepositoryRegistry} that gates artifact
     * storage. Abstract behavior profiles are validated but never mounted.</p>
     *
     * <p>The single {@code block()} below is the runtime-boundary composition
     * wait: this bean is constructed once at startup, not in a reactive request
     * chain. The baseline permits blocking/subscribe only at the runtime
     * boundary, and this wiring is exactly that boundary.</p>
     */
    @Bean
    RepositoryRegistry repositoryRegistry(ProfileYamlParser parser, ProfileCompilationService service) {
        List<ProfileCompilationResult> results = bundledProfiles()
            .flatMap(parser::parse)
            .collectList()
            .flatMapMany(service::compile)
            .collectList()
            .block();
        List<Repository> repositories = results.stream()
            .filter(r -> r instanceof ProfileCompilationResult.InstantiatedRepository)
            .map(r -> ((ProfileCompilationResult.InstantiatedRepository) r).repository())
            .toList();
        return new RepositoryRegistry(repositories);
    }

    /**
     * Discovers the bundled profile YAML resources by scanning the classpath
     * {@code /profiles/} directory for {@code *.yaml} files, returning their
     * text. Package-manager-neutral: production code never names a profile id.
     */
    private Flux<String> bundledProfiles() {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        try {
            Resource[] resources = resolver.getResources("classpath:/profiles/*.yaml");
            return Flux.fromIterable(Arrays.stream(resources)
                .map(this::readResource)
                .toList());
        } catch (IOException e) {
            throw new IllegalStateException("failed to scan bundled profile resources", e);
        }
    }

    private String readResource(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(
                "failed to read bundled profile resource '" + resource.getFilename() + "'", e);
        }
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
}
