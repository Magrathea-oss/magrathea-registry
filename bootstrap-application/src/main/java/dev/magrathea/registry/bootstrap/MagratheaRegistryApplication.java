package dev.magrathea.registry.bootstrap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Composition root of Magrathea Registry.
 *
 * <p>Scaffolding placeholder: a runnable Spring Boot WebFlux 3.x application
 * with an empty context. Real beans (infrastructure implementations, API
 * adapter handlers, YAML profile wiring) are added in later slices. This
 * class contains no domain or application logic.</p>
 */
@SpringBootApplication
public class MagratheaRegistryApplication {

    public static void main(String[] args) {
        SpringApplication.run(MagratheaRegistryApplication.class, args);
    }
}
