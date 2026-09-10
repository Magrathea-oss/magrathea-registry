package dev.magrathea.registry.acceptance;

import dev.magrathea.registry.application.DuplicateMountException;
import dev.magrathea.registry.application.MissingProxyDependenciesException;
import dev.magrathea.registry.application.ProfileCompilationResult;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.Repository;
import dev.magrathea.registry.application.RepositoryMountService;
import dev.magrathea.registry.domain.MissingProxyDependencies;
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
 * Cucumber glue for the REQ-PRO-002 scenarios of
 * {@code features/repository-mounting.feature}:
 * "Mount a hosted Repository without an Upstream", "Mount a proxy Repository with a
 * declared Upstream and a Cache", and "Reject mounting a proxy Repository without an
 * Upstream or a Cache".
 *
 * <p>Story BDD validation wires the real application use case
 * ({@link ProfileCompilationService}) with the real profile parser port
 * implementation ({@link SnakeYamlProfileParser}) and the real application mount
 * boundary ({@link RepositoryMountService}) — no HTTP server, no Spring context,
 * and no fake production state. Every assertion checks observed behavior: the
 * bundled Concrete Profile {@code team-releases} is compiled to an
 * {@link ProfileCompilationResult.InstantiatedRepository} of Kind hosted and mounted
 * without the proxy policy; the proxy Concrete Profile {@code central-mirror} is
 * compiled with a declared Upstream and Cache and mounted through the domain
 * {@link ProxyMountPolicy} only when both are declared; a proxy mount missing an
 * Upstream and/or Cache is rejected with a typed
 * {@link MissingProxyDependenciesException} and is never mounted.</p>
 *
 * <p>A hosted Repository has no Upstream: the application-level {@link Repository}
 * carries {@code null} upstream and cache, so the honest assertion is that the
 * mounted Repository is of {@link RepositoryKind.Hosted} and that it carries the
 * hosted {@link ProtocolBehavior} it selects from its bundled abstract profile. A
 * proxy Repository carries its declared Upstream and Cache; the mount policy is
 * applied at the mount boundary, never at compilation.</p>
 *
 * <p>The returned {@link Mono} is completed on the test thread (the same
 * test-side subscription idiom MavenHostedSteps already uses); production
 * chains never block or subscribe.</p>
 */
public class RepositoryMountingSteps {

    /** The declared Cache name for the proxy scenario "central-mirror". */
    private static final String DECLARED_CACHE = "central-mirror-cache";

    private ProfileYamlParser parser;
    private ProfileCompilationService compilation;
    private RepositoryMountService mountService;
    private Repository compiledRepository;
    private MissingProxyDependenciesException mountRejection;
    private DuplicateMountException duplicateMountRejection;
    private Repository firstMountedRepository;
    private String attemptedRepositoryId;
    private String declaredUpstream;
    private String declaredCache;

    @Before
    public void setup() {
        parser = new SnakeYamlProfileParser();
        compilation = new ProfileCompilationService();
        mountService = new RepositoryMountService();
        compiledRepository = null;
        mountRejection = null;
        duplicateMountRejection = null;
        firstMountedRepository = null;
        attemptedRepositoryId = null;
        declaredUpstream = null;
        declaredCache = null;
    }

    @Given("a compiled Concrete Profile {string} of Kind hosted")
    public void compiledConcreteProfileOfKindHosted(String profileId) {
        compiledRepository = compileHosted(profileId);
    }

    @Given("the Registry already mounts Repository {string}")
    public void registryAlreadyMountsRepository(String repositoryId) {
        // The Registry holds the first mount of the globally unique Repository
        // name; this is the existing Repository that a duplicate Mount must keep.
        Repository repository = compileHosted(repositoryId);
        compiledRepository = repository;
        firstMountedRepository = repository;
        mountService.mount(repository);
    }

    @Given("a compiled Concrete Profile {string} of Kind proxy")
    public void compiledConcreteProfileOfKindProxy(String profileId) {
        declaredUpstream = null;
        declaredCache = null;
        mountRejection = null;
        compileProxy(profileId, null, null);
    }

    @And("{string} declares Upstream {string}")
    public void declaresUpstream(String profileId, String url) {
        declaredUpstream = url;
        compileProxy(profileId, declaredUpstream, declaredCache);
    }

    @And("{string} declares a Cache")
    public void declaresCache(String profileId) {
        declaredCache = DECLARED_CACHE;
        compileProxy(profileId, declaredUpstream, declaredCache);
    }

    @And("{string} declares no Upstream and no Cache")
    public void declaresNoUpstreamAndNoCache(String profileId) {
        declaredUpstream = null;
        declaredCache = null;
        compileProxy(profileId, null, null);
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
        mountService.mount(compiledRepository);
    }

    @When("an operator attempts to mount Repository {string} in the Registry")
    public void operatorAttemptsToMountRepository(String repositoryId) {
        if (compiledRepository == null) {
            throw new AssertionError("no compiled Repository is held to mount");
        }
        if (!repositoryId.equals(compiledRepository.id())) {
            throw new AssertionError("the mounted Repository id '" + repositoryId
                + "' does not match the compiled Repository '" + compiledRepository.id() + "'");
        }
        try {
            mountService.mount(compiledRepository);
            throw new AssertionError("the proxy Repository '" + repositoryId
                + "' was mounted without a declared Upstream and Cache");
        } catch (MissingProxyDependenciesException rejection) {
            mountRejection = rejection;
        }
    }

    @When("an operator attempts to Mount another Repository named {string}")
    public void operatorAttemptsToMountAnotherRepository(String repositoryId) {
        if (compiledRepository == null) {
            throw new AssertionError("no compiled Repository is held to mount");
        }
        // A duplicate Mount must be rejected by name/id, not object identity:
        // compile a fresh Repository carrying the same globally unique id and
        // attempt to mount that distinct instance. The first instance
        // (firstMountedRepository) is the one the Registry retains.
        Repository another = compileHosted(repositoryId);
        if (!repositoryId.equals(another.id())) {
            throw new AssertionError("the attempted Repository id '" + repositoryId
                + "' does not match the compiled Repository '" + another.id() + "'");
        }
        attemptedRepositoryId = repositoryId;
        try {
            mountService.mount(another);
            throw new AssertionError("the duplicate Repository '" + repositoryId
                + "' was mounted without a rejection");
        } catch (DuplicateMountException rejection) {
            duplicateMountRejection = rejection;
        }
    }

    @Then("the Registry mounts Repository {string} with Kind hosted")
    public void registryMountsRepositoryWithKindHosted(String repositoryId) {
        Repository mounted = mountService.find(repositoryId)
            .orElseThrow(() -> new AssertionError("Repository '" + repositoryId
                + "' is not mounted in the Registry"));
        if (!(mounted.kind() instanceof RepositoryKind.Hosted)) {
            throw new AssertionError("mounted Repository '" + repositoryId
                + "' is not of Kind hosted: " + mounted.kind().kindName());
        }
    }

    @And("Repository {string} requires no Upstream")
    public void repositoryRequiresNoUpstream(String repositoryId) {
        Repository mounted = mountService.find(repositoryId)
            .orElseThrow(() -> new AssertionError("Repository '" + repositoryId
                + "' is not mounted in the Registry"));
        if (!(mounted.kind() instanceof RepositoryKind.Hosted)) {
            throw new AssertionError("mounted Repository '" + repositoryId
                + "' is not of Kind hosted, so it cannot be a hosted Repository with no Upstream");
        }
        // A hosted Repository has no Upstream: the application-level Repository
        // carries null upstream and cache. The hosted behavior it selects is present
        // through the compiled protocol behavior.
        if (mounted.protocol() == null) {
            throw new AssertionError("mounted hosted Repository '" + repositoryId
                + "' carries no hosted protocol behavior");
        }
    }

    @Then("the Registry mounts Repository {string} with Kind proxy")
    public void registryMountsRepositoryWithKindProxy(String repositoryId) {
        Repository mounted = mountService.find(repositoryId)
            .orElseThrow(() -> new AssertionError("Repository '" + repositoryId
                + "' is not mounted in the Registry"));
        if (!(mounted.kind() instanceof RepositoryKind.Proxy)) {
            throw new AssertionError("mounted Repository '" + repositoryId
                + "' is not of Kind proxy: " + mounted.kind().kindName());
        }
    }

    @And("the mounted Repository {string} uses the declared Upstream and Cache")
    public void mountedRepositoryUsesDeclaredUpstreamAndCache(String repositoryId) {
        Repository mounted = mountService.find(repositoryId)
            .orElseThrow(() -> new AssertionError("Repository '" + repositoryId
                + "' is not mounted in the Registry"));
        if (mounted.upstream() == null || !mounted.upstream().url().equals(declaredUpstream)) {
            throw new AssertionError("mounted Repository '" + repositoryId
                + "' does not use the declared Upstream '" + declaredUpstream + "': " + mounted.upstream());
        }
        if (mounted.cache() == null || !mounted.cache().name().equals(declaredCache)) {
            throw new AssertionError("mounted Repository '" + repositoryId
                + "' does not use the declared Cache '" + declaredCache + "': " + mounted.cache());
        }
    }

    @Then("the Registry rejects the Mount with a missing Upstream and Cache error")
    public void registryRejectsMountWithMissingUpstreamAndCacheError() {
        if (mountRejection == null) {
            throw new AssertionError("no missing Upstream/Cache rejection was captured");
        }
        MissingProxyDependencies missing = mountRejection.missing();
        if (!missing.missingUpstream() && !missing.missingCache()) {
            throw new AssertionError("the rejection carries no missing proxy dependency");
        }
    }

    @Then("the Registry rejects the duplicate Mount")
    public void registryRejectsTheDuplicateMount() {
        if (duplicateMountRejection == null) {
            throw new AssertionError("no duplicate Mount rejection was captured");
        }
        String duplicateId = duplicateMountRejection.duplicateId();
        if (duplicateId == null || !duplicateId.equals(attemptedRepositoryId)) {
            throw new AssertionError("the duplicate rejection carries the wrong id '" + duplicateId
                + "', expected '" + attemptedRepositoryId + "'");
        }
    }

    @And("the Registry does not mount Repository {string}")
    public void registryDoesNotMountRepository(String repositoryId) {
        if (mountService.find(repositoryId).isPresent()) {
            throw new AssertionError("Repository '" + repositoryId
                + "' was mounted despite the missing Upstream/Cache rejection");
        }
    }

    @And("the Registry keeps the existing Repository {string}")
    public void registryKeepsTheExistingRepository(String repositoryId) {
        Repository mounted = mountService.find(repositoryId)
            .orElseThrow(() -> new AssertionError("Repository '" + repositoryId
                + "' is not mounted in the Registry"));
        if (mounted != firstMountedRepository) {
            throw new AssertionError("Repository '" + repositoryId
                + "' was overwritten by the duplicate Mount");
        }
        if (!(mounted.kind() instanceof RepositoryKind.Hosted)) {
            throw new AssertionError("mounted Repository '" + repositoryId
                + "' is not of Kind hosted: " + mounted.kind().kindName());
        }
        if (mounted.protocol() == null) {
            throw new AssertionError("mounted hosted Repository '" + repositoryId
                + "' carries no hosted protocol behavior");
        }
    }

    private Repository compileHosted(String profileId) {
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
        Repository repository = repositories.get(0);
        if (!(repository.kind() instanceof RepositoryKind.Hosted)) {
            throw new AssertionError("compiled Repository '" + profileId
                + "' is not of Kind hosted: " + repository.kind().kindName());
        }
        return repository;
    }

    private void compileProxy(String profileId, String upstream, String cache) {
        String yaml = "id: " + profileId + "\n"
            + "kind: concrete\n"
            + "repository-kind: proxy\n"
            + "native-path: " + profileId + "\n"
            + "inherits:\n  - maven-hosted\n";
        if (upstream != null) {
            yaml += "upstream: " + upstream + "\n";
        }
        if (cache != null) {
            yaml += "cache: " + cache + "\n";
        }
        ProfileDocument behavior = parser.parse(resource("maven-hosted")).block();
        ProfileDocument concrete = parser.parse(yaml).block();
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
        if (!(compiledRepository.kind() instanceof RepositoryKind.Proxy)) {
            throw new AssertionError("compiled Repository '" + profileId
                + "' is not of Kind proxy: " + compiledRepository.kind().kindName());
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
