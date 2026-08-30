package dev.magrathea.registry.bootstrap;

import dev.magrathea.registry.api.adapter.MavenArtifactController;
import dev.magrathea.registry.api.adapter.ProfileCompilationController;
import dev.magrathea.registry.application.MavenArtifactService;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.infrastructure.FilesystemBlobStore;
import dev.magrathea.registry.infrastructure.Sha256Digest;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

/**
 * Composition root wiring for the Magrathea Registry Spring Boot application.
 *
 * <p>Declares the infrastructure adapters ({@link ProfileYamlParser} SnakeYaml,
 * {@link DigestCalculator} SHA-256, and the filesystem {@link BlobStore}), the
 * application use cases ({@link ProfileCompilationService} and
 * {@link MavenArtifactService}), and the inbound HTTP adapters
 * ({@link ProfileCompilationController} and {@link MavenArtifactController}).
 * Controllers depend on application ports, never on concrete infrastructure, so
 * the infrastructure choice stays at the composition root. No domain logic here.</p>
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
    BlobStore blobStore(
            @Value("${registry.data-dir:registry-data}") String dataDir,
            DigestCalculator digestCalculator) {
        return new FilesystemBlobStore(Path.of(dataDir), digestCalculator);
    }

    @Bean
    ProfileCompilationService profileCompilationService() {
        return new ProfileCompilationService();
    }

    @Bean
    MavenArtifactService mavenArtifactService(
            BlobStore blobStore, DigestCalculator digestCalculator) {
        return new MavenArtifactService(blobStore, digestCalculator);
    }

    @Bean
    ProfileCompilationController profileCompilationController(
            ProfileYamlParser parser, ProfileCompilationService service) {
        return new ProfileCompilationController(parser, service);
    }

    @Bean
    MavenArtifactController mavenArtifactController(MavenArtifactService service) {
        return new MavenArtifactController(service);
    }
}
