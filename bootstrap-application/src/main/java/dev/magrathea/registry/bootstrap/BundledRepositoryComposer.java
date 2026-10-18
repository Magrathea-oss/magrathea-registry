package dev.magrathea.registry.bootstrap;

import dev.magrathea.registry.application.ProfileCompilationResult;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.ProfileInheritanceCycleException;
import dev.magrathea.registry.application.Repository;
import dev.magrathea.registry.application.RepositoryMountService;
import dev.magrathea.registry.application.RepositoryRegistry;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Startup composer that mounts the Repositories instantiated from the bundled
 * profiles (repository mounting, REQ-PRO-001 / REQ-MVN-001).
 *
 * <p>This type owns one coherent startup responsibility: read the bundled signed
 * profile YAML resources from the classpath {@code /profiles/} directory
 * (package-manager-neutral: production logic never names a profile id), compile
 * the profile set once via the application use case, and mount every concrete
 * Repository into the {@link RepositoryRegistry} that gates artifact storage.
 * Abstract behavior profiles are validated but never mounted and are reported
 * only at DEBUG level to keep startup output minimal; the mounted repositories
 * are reported in one INFO line.</p>
 *
 * <p>Runtime boundary: the single {@code block()} below is the documented startup
 * composition wait — the bean is constructed once during context refresh, never
 * inside a reactive request chain, and no {@code subscribe()} is introduced in any
 * request chain. On a rejected bundled profile set (inheritance cycle) startup
 * fails fast: the failing profile-set error is logged at ERROR level and the
 * process exits with code 1; a bare stack-trace dump is deliberately avoided
 * because a rejected bundled profile set is an expected, user-visible
 * configuration error, and the Spring bean factory never silently swallows the
 * typed rejection.</p>
 */
final class BundledRepositoryComposer {

    private static final Logger log = LoggerFactory.getLogger(BundledRepositoryComposer.class);

    private final ProfileYamlParser parser;
    private final ProfileCompilationService service;

    BundledRepositoryComposer(ProfileYamlParser parser, ProfileCompilationService service) {
        this.parser = parser;
        this.service = service;
    }

    /**
     * Compiles the bundled profile set and mounts the concrete Repositories.
     *
     * @return the mounted {@link RepositoryRegistry}
     */
    RepositoryRegistry composeRepositoryRegistry() {
        List<ProfileCompilationResult> results;
        try {
            results = bundledProfiles()
                .flatMap(parser::parse)
                .collectList()
                .flatMapMany(service::compile)
                .collectList()
                .block();
        } catch (ProfileInheritanceCycleException e) {
            log.error("Bundled profile composition REJECTED: {}", e.getMessage());
            log.error("Startup failed: no Repository is instantiated from any profile in the cycle; "
                + "fix the bundled profile set and restart.");
            System.exit(1);
            return null; // not reached: System.exit(1) terminated the process
        }

        RepositoryMountService mountService = new RepositoryMountService();
        List<Repository> repositories = new ArrayList<>();
        for (ProfileCompilationResult result : results) {
            if (result instanceof ProfileCompilationResult.InstantiatedRepository ir) {
                repositories.add(mountService.mount(ir.repository()));
            } else if (result instanceof ProfileCompilationResult.ValidatedAbstract va) {
                log.debug("Profile '{}' -> VALIDATED ABSTRACT behavior bundle; never mounted as a Repository.",
                    va.profile().id());
            }
        }
        log.info("Mounted {} repositories from bundled profiles: {}", repositories.size(),
            repositories.stream().map(Repository::id).toList());
        return new RepositoryRegistry(repositories);
    }

    /**
     * Discovers the bundled profile YAML resources by scanning the classpath
     * {@code /profiles/} directory for {@code *.yaml} files, returning their text.
     */
    private Flux<String> bundledProfiles() {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        try {
            Resource[] resources = resolver.getResources("classpath*:/profiles/*.yaml");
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
}
