package dev.magrathea.registry.bootstrap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Composition root of Magrathea Registry.
 *
 * <p>Runnable Spring Boot WebFlux 3.x application. The default component scan
 * discovers {@link RegistryCompositionRoot} in this package, which wires the
 * SnakeYaml infrastructure parser, the profile-compilation use case, and the
 * inbound HTTP adapter ({@code POST /profiles/compile}). This class contains no
 * domain or application logic.</p>
 */
@SpringBootApplication
public class MagratheaRegistryApplication {

    public static void main(String[] args) {
        SpringApplication.run(MagratheaRegistryApplication.class, args);
    }
}
