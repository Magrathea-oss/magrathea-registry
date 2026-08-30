package dev.magrathea.registry.bootstrap;

import dev.magrathea.registry.api.adapter.ProfileCompilationController;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Composition root wiring for the Magrathea Registry Spring Boot application.
 *
 * <p>Declares the infrastructure {@link ProfileYamlParser} (SnakeYaml), the
 * {@link ProfileCompilationService} application use case, and the inbound
 * {@link ProfileCompilationController} HTTP adapter. The controller depends on
 * the {@code ProfileYamlParser} port, never on the concrete parser, so the
 * infrastructure choice stays at the composition root. No domain logic here.</p>
 */
@Configuration
public class RegistryCompositionRoot {

    @Bean
    ProfileYamlParser profileYamlParser() {
        return new SnakeYamlProfileParser();
    }

    @Bean
    ProfileCompilationService profileCompilationService() {
        return new ProfileCompilationService();
    }

    @Bean
    ProfileCompilationController profileCompilationController(
            ProfileYamlParser parser, ProfileCompilationService service) {
        return new ProfileCompilationController(parser, service);
    }
}
