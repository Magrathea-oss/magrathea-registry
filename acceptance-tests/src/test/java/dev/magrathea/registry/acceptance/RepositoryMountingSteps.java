package dev.magrathea.registry.acceptance;

import dev.magrathea.registry.application.ProfileCompilationResult;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.Repository;
import dev.magrathea.registry.application.RepositoryRegistry;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import io.cucumber.java.Before;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Cucumber glue for the REQ-PRO-002 scenario of
 * {@code features/repository-mounting.feature}:
 * "Mount a hosted Repository without an Upstream".
 *
 * <p>Story BDD validation wires the real application use case
 * ({@link ProfileCompilationService}) with the real profile parser port
 * implementation ({@link SnakeYamlProfileParser}) and the real application
 * registry ({@link RepositoryRegistry}) — no HTTP server, no Spring context,
 * and no fake production state. Every assertion checks observed behavior: the
 * bundled Concrete Profile {@code team-releases} is compiled to an
 * {@link ProfileCompilationResult.InstantiatedRepository} of Kind hosted, the
 * operator mounts it under its globally unique id, and the Registry holds it
 * with Kind hosted and no Upstream.</p>
 *
 * <p>A hosted Repository has no Upstream: the application-level
 * {@link Repository} carries no upstream field at all (no upstream accessor
 * exists in the domain/application model), so the honest assertion is that the
 * mounted Repository is of {@link RepositoryKind.Hosted} and that it carries
 * the hosted {@link ProtocolBehavior} it selects from its bundled abstract
 * profile. No proxy/cache/group semantics are invented.</p>
 *
 * <p>The returned {@link Mono} is completed on the test thread (the same
 * test-side subscription idiom MavenHostedSteps already uses); production
 * chains never block or subscribe.</p>
 */
public class RepositoryMountingSteps {

    private ProfileYamlParser parser;
    private ProfileCompilationService compilation;
    private Repository compiledRepository;
    private RepositoryRegistry registry;

    @Before
    public void setup() {
        parser = new SnakeYamlProfileParser();
        compilation = new ProfileCompilationService();
        compiledRepository = null;
        registry = null;
    }

    @Given("a compiled Concrete Profile {string} of Kind hosted")
    public void compiledConcreteProfileOfKindHosted(String profileId) {
        // A Concrete Profile selects its bundled behavior through its inherited
        // abstract profile, so the compile set must carry the parent too.
        ProfileDocument behavior = parser.parse(resource("maven-hosted")).block();
        ProfileDocument concrete = parser.parse(resource(profileId)).block();
        List<Repository> repositories = compilation.compile(List.of(behavior, concrete))
            .collectList().block().stream()
            .filter(r -> r instanceof ProfileCompilationResult.InstantiatedRepository)
            .map(r -> ((ProfileCompilationResult.InstantiatedRepository) r).repository())
            .toList();
        if (repositories.size() != 1) {
            throw new AssertionError("expected exactly one instantiated Repository from '" + profileId
                + "', got " + repositories.size());
        }
        compiledRepository = repositories.get(0);
        if (!(compiledRepository.kind() instanceof RepositoryKind.Hosted)) {
            throw new AssertionError("compiled Repository '" + profileId
                + "' is not of Kind hosted: " + compiledRepository.kind().kindName());
        }
    }

    @When("an operator mounts Repository {string} in the Registry")
    public void operatorMountsRepository(String repositoryId) {
        if (compiledRepository == null) {
            throw new AssertionError("no compiled Repository is held to mount");
        }
        if (!repositoryId.equals(compiledRepository.id())) {
            throw new AssertionError("the mounted Repository id '" + repositoryId
                + "' does not match the compiled Repository '" + compiledRepository.id() + "'");
        }
        registry = new RepositoryRegistry(List.of(compiledRepository));
    }

    @Then("the Registry mounts Repository {string} with Kind hosted")
    public void registryMountsRepositoryWithKindHosted(String repositoryId) {
        if (registry == null) {
            throw new AssertionError("no Registry was constructed for the mount");
        }
        Repository mounted = registry.find(repositoryId)
            .orElseThrow(() -> new AssertionError("Repository '" + repositoryId
                + "' is not mounted in the Registry"));
        if (!(mounted.kind() instanceof RepositoryKind.Hosted)) {
            throw new AssertionError("mounted Repository '" + repositoryId
                + "' is not of Kind hosted: " + mounted.kind().kindName());
        }
    }

    @And("Repository {string} requires no Upstream")
    public void repositoryRequiresNoUpstream(String repositoryId) {
        if (registry == null) {
            throw new AssertionError("no Registry was constructed for the mount");
        }
        Repository mounted = registry.find(repositoryId)
            .orElseThrow(() -> new AssertionError("Repository '" + repositoryId
                + "' is not mounted in the Registry"));
        if (!(mounted.kind() instanceof RepositoryKind.Hosted)) {
            throw new AssertionError("mounted Repository '" + repositoryId
                + "' is not of Kind hosted, so it cannot be a hosted Repository with no Upstream");
        }
        // A hosted Repository has no Upstream: the application-level Repository
        // carries no upstream field at all (no upstream accessor exists in the
        // domain/application model). The hosted behavior it selects is present
        // through the compiled protocol behavior.
        if (mounted.protocol() == null) {
            throw new AssertionError("mounted hosted Repository '" + repositoryId
                + "' carries no hosted protocol behavior");
        }
    }

    private String resource(String profileId) {
        String resource = "/profiles/" + profileId + ".yaml";
        try (InputStream in = RepositoryMountingSteps.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new AssertionError("bundled profile resource '" + resource + "' is missing");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new AssertionError("failed to read bundled profile resource '" + resource + "': "
                + failure.getMessage(), failure);
        }
    }
}
