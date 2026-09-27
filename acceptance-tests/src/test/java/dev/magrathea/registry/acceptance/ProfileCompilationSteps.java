package dev.magrathea.registry.acceptance;

import dev.magrathea.registry.api.adapter.CompileError;
import dev.magrathea.registry.api.adapter.CompileRequest;
import dev.magrathea.registry.api.adapter.CompileResponse;
import dev.magrathea.registry.api.adapter.CompiledProfile;
import dev.magrathea.registry.api.adapter.ProfileCompilationController;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.domain.ProfileKind;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import io.cucumber.java.Before;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.springframework.http.ResponseEntity;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Cucumber glue for the REQ-PRO-001 scenarios of
 * {@code features/profile-compilation.feature}:
 * "Validate an Abstract Profile without mounting it", "Instantiate a Concrete
 * Profile as a Repository", "Reject an inheritance cycle at compilation", and
 * "Reject an unknown profile identifier with a typed invalid-request outcome".
 *
 * <p>Story BDD validation wires the real inbound adapter
 * ({@link ProfileCompilationController}) in-process with the real profile
 * parser port implementation ({@link SnakeYamlProfileParser}) and the real
 * application use case ({@link ProfileCompilationService}) — no HTTP server,
 * no Spring context, and no fake production state. Every assertion checks
 * observed behavior: the validated-abstract outcome of an Abstract Profile with
 * no mounted Repository, the instantiated mountable Repository of a Concrete
 * Profile, the typed {@code INHERITANCE_CYCLE} rejection of a cyclic profile
 * set, and the typed {@code INVALID_REQUEST} error naming the unknown profile
 * id with no successful compilation outcome.</p>
 *
 * <p>The returned {@link Mono} is completed on the test thread (the same
 * test-side subscription idiom MavenHostedSteps already uses); production
 * chains never block or subscribe.</p>
 */
public class ProfileCompilationSteps {

    private ProfileCompilationController controller;
    private ProfileYamlParser parser;
    private ProfileDocument document;
    private String inheritedParent;
    private CompileRequest request;
    private ResponseEntity<Object> response;
    private Object responseBody;
    private String signingProfileId;

    @Before
    public void setup() {
        parser = new SnakeYamlProfileParser();
        ProfileCompilationService service = new ProfileCompilationService();
        controller = new ProfileCompilationController(parser, service);
        document = null;
        inheritedParent = null;
        request = null;
        response = null;
        responseBody = null;
        signingProfileId = null;
    }

    @Given("a Concrete hosted Profile {string} has signing policy {string}")
    public void concreteProfileHasSigningPolicy(String profileId, String declaration) {
        String abstractId = profileId + "-behavior";
        String signing = switch (declaration) {
            case "omitted" -> "";
            case "disabled" -> "signing:\n  mode: disabled\n";
            default -> throw new AssertionError("unsupported signing policy declaration '"
                + declaration + "'");
        };
        String behavior = """
            id: %s
            kind: abstract
            repository-kind: hosted
            protocol:
              checksum-sidecar-suffix: .sha256
              metadata-suffix: .metadata
            """.formatted(abstractId);
        String concrete = """
            id: %s
            kind: concrete
            repository-kind: hosted
            native-path: %s
            inherits:
              - %s
            %s""".formatted(profileId, profileId, abstractId, signing);
        signingProfileId = profileId;
        request = new CompileRequest(List.of(concrete, behavior));
    }

    @Then("the compiled Repository uses signing mode {string}")
    public void compiledRepositoryUsesSigningMode(String expectedMode) {
        if (response == null || response.getStatusCode().value() != 200) {
            throw new AssertionError("signing-policy compilation was not accepted with HTTP 200");
        }
        CompiledProfile profile = compiled(signingProfileId);
        if (profile.repository() == null) {
            throw new AssertionError("compiled profile '" + signingProfileId
                + "' carries no Repository view");
        }
        String actualMode = new com.fasterxml.jackson.databind.ObjectMapper()
            .valueToTree(profile.repository()).path("signingMode").asText();
        if (!expectedMode.equals(actualMode)) {
            throw new AssertionError("compiled Repository signing mode: expected '" + expectedMode
                + "', got '" + (actualMode.isEmpty() ? "<absent>" : actualMode) + "'");
        }
    }

    @Given("the Registry is asked to compile the profile id {string}")
    public void askedToCompileProfileId(String profileId) {
        request = new CompileRequest(java.util.List.of(profileId));
    }

    @When("the Registry compiles the requested profile set")
    public void registryCompilesRequestedProfileSet() {
        if (request == null) {
            throw new AssertionError("no compile request was prepared");
        }
        response = controller.compile(request).block();
        if (response == null) {
            throw new AssertionError("the Registry produced no response for the compile request");
        }
        responseBody = response.getBody();
    }

    @Then("the Registry rejects the request with an invalid-request error naming {string} as the unknown profile id")
    public void rejectsRequestNamingUnknownProfileId(String unknownProfileId) {
        if (response.getStatusCode().value() != 400) {
            throw new AssertionError("unknown profile id was not rejected with 400; got HTTP "
                + response.getStatusCode().value());
        }
        if (!(responseBody instanceof CompileError error)) {
            throw new AssertionError("the rejection body is not a CompileError: "
                + (responseBody == null ? "empty body" : responseBody.getClass().getName()));
        }
        if (!"INVALID_REQUEST".equals(error.error())) {
            throw new AssertionError("expected typed error INVALID_REQUEST, got '" + error.error() + "'");
        }
        if (error.message() == null || !error.message().contains(unknownProfileId)) {
            throw new AssertionError("rejection message does not name the unknown profile id '"
                + unknownProfileId + "': " + error.message());
        }
    }

    @And("no Repository is instantiated and no Abstract Profile is validated from the unknown identifier")
    public void noRepositoryInstantiatedAndNoAbstractValidated() {
        // The typed rejection is the terminal outcome: the response body is the
        // CompileError, never a successful CompileResponse, so no
        // VALIDATED_ABSTRACT outcome and no instantiated Repository view can be
        // present.
        if (responseBody instanceof CompileResponse) {
            throw new AssertionError("an unknown profile id must never yield a successful CompileResponse");
        }
        if (responseBody instanceof CompileError) {
            return;
        }
        throw new AssertionError("unexpected response body: "
            + (responseBody == null ? "empty body" : responseBody.getClass().getName()));
    }

    @Given("an Abstract Profile {string} is registered in the Registry")
    public void abstractProfileIsRegistered(String abstractProfileId) {
        String yaml = bundledProfile(abstractProfileId);
        document = parser.parse(yaml).block();
        if (document == null) {
            throw new AssertionError("the bundled Abstract Profile '" + abstractProfileId
                + "' did not parse to a typed document");
        }
    }

    @And("{string} declares hosted behavior without a Native Path")
    public void declaresHostedBehaviorWithoutNativePath(String abstractProfileId) {
        if (!abstractProfileId.equals(document.profile().id())) {
            throw new AssertionError("parsed profile id '" + document.profile().id()
                + "' does not match the declared Abstract Profile '" + abstractProfileId + "'");
        }
        if (!(document.profile().kind() instanceof ProfileKind.Abstract)) {
            throw new AssertionError("parsed profile '" + abstractProfileId + "' is not abstract");
        }
        if (!(document.profile().repositoryKind() instanceof RepositoryKind.Hosted)) {
            throw new AssertionError("Abstract Profile '" + abstractProfileId
                + "' does not declare hosted behavior");
        }
        if (document.profile().nativePath() != null) {
            throw new AssertionError("Abstract Profile '" + abstractProfileId
                + "' declares a Native Path: " + document.profile().nativePath());
        }
        if (document.protocol() == null) {
            throw new AssertionError("Abstract Profile '" + abstractProfileId
                + "' declares no bundled protocol behavior");
        }
        if (!document.inherits().isEmpty()) {
            throw new AssertionError("Abstract Profile '" + abstractProfileId
                + "' unexpectedly inherits: " + document.inherits());
        }
    }

    @When("the Registry compiles the Abstract Profile {string}")
    public void compilesAbstractProfile(String abstractProfileId) {
        request = new CompileRequest(List.of(abstractProfileId));
        response = controller.compile(request).block();
        if (response == null) {
            throw new AssertionError("the Registry produced no response for the abstract compilation of '"
                + abstractProfileId + "'");
        }
        responseBody = response.getBody();
    }

    @Then("the Registry validates {string} against the protocol schema")
    public void validatesAgainstProtocolSchema(String abstractProfileId) {
        if (response.getStatusCode().value() != 200) {
            throw new AssertionError("abstract compilation was not validated with HTTP 200; got HTTP "
                + response.getStatusCode().value());
        }
        CompiledProfile entry = compiled(abstractProfileId);
        if (!"VALIDATED_ABSTRACT".equals(entry.status())) {
            throw new AssertionError("expected abstract validation status VALIDATED_ABSTRACT for '"
                + abstractProfileId + "', got '" + entry.status() + "'");
        }
    }

    @And("the Registry records {string} as validated and abstract")
    public void recordsValidatedAndAbstract(String abstractProfileId) {
        CompiledProfile entry = compiled(abstractProfileId);
        if (!"abstract".equals(entry.kind())) {
            throw new AssertionError("expected recorded kind 'abstract' for '" + abstractProfileId
                + "', got '" + entry.kind() + "'");
        }
        if (!"VALIDATED_ABSTRACT".equals(entry.status())) {
            throw new AssertionError("expected recorded status VALIDATED_ABSTRACT for '" + abstractProfileId
                + "', got '" + entry.status() + "'");
        }
        if (entry.repository() != null) {
            throw new AssertionError("validated Abstract Profile '" + abstractProfileId
                + "' unexpectedly records a Repository view");
        }
    }

    @And("the Registry never mounts {string} as a Repository")
    public void neverMountsAsRepository(String abstractProfileId) {
        CompiledProfile entry = compiled(abstractProfileId);
        if (entry.repository() != null) {
            throw new AssertionError("validated Abstract Profile '" + abstractProfileId
                + "' was mounted as a Repository");
        }
    }

    @Given("a Concrete Profile {string} inherits the Abstract Profile {string}")
    public void concreteProfileInheritsAbstractProfile(String concreteProfileId, String abstractParentId) {
        String yaml = bundledProfile(concreteProfileId);
        document = parser.parse(yaml).block();
        if (document == null) {
            throw new AssertionError("the bundled Concrete Profile '" + concreteProfileId
                + "' did not parse to a typed document");
        }
        if (!(document.profile().kind() instanceof ProfileKind.Concrete)) {
            throw new AssertionError("parsed profile '" + concreteProfileId + "' is not concrete");
        }
        if (!document.inherits().contains(abstractParentId)) {
            throw new AssertionError("Concrete Profile '" + concreteProfileId
                + "' does not inherit the Abstract Profile '" + abstractParentId + "': "
                + document.inherits());
        }
        // Remember the inherited parent: a concrete profile selects its bundled
        // behavior through the inherited parent, so the compile set must carry
        // the parent document too.
        inheritedParent = abstractParentId;
    }

    @And("{string} selects the hosted behavior and declares Native Path {string}")
    public void selectsHostedBehaviorAndDeclaresNativePath(String concreteProfileId, String nativePath) {
        if (!concreteProfileId.equals(document.profile().id())) {
            throw new AssertionError("parsed profile id '" + document.profile().id()
                + "' does not match the declared Concrete Profile '" + concreteProfileId + "'");
        }
        if (!(document.profile().repositoryKind() instanceof RepositoryKind.Hosted)) {
            throw new AssertionError("Concrete Profile '" + concreteProfileId
                + "' does not select hosted behavior");
        }
        if (document.profile().nativePath() == null
            || !nativePath.equals(document.profile().nativePath().toString())) {
            throw new AssertionError("Concrete Profile '" + concreteProfileId
                + "' declares Native Path " + document.profile().nativePath()
                + " instead of '" + nativePath + "'");
        }
        if (document.protocol() != null) {
            throw new AssertionError("Concrete Profile '" + concreteProfileId
                + "' declares its own protocol rules instead of selecting the inherited hosted behavior");
        }
    }

    @When("the Registry compiles the Concrete Profile {string}")
    public void compilesConcreteProfile(String concreteProfileId) {
        // The compile set carries the inherited parent too: a concrete profile
        // selects its bundled abstract behavior through the inherited parent, so
        // the parent document must be part of the compiled set.
        request = new CompileRequest(List.of(concreteProfileId, inheritedParent));
        response = controller.compile(request).block();
        if (response == null) {
            throw new AssertionError("the Registry produced no response for the concrete compilation of '"
                + concreteProfileId + "'");
        }
        responseBody = response.getBody();
    }

    @Then("the Registry instantiates a Repository of Kind hosted at Native Path {string}")
    public void instantiatesRepositoryOfKindAtNativePath(String repositoryIdAndNativePath) {
        if (response.getStatusCode().value() != 200) {
            throw new AssertionError("concrete compilation was not accepted with HTTP 200; got HTTP "
                + response.getStatusCode().value());
        }
        // In this scenario the Concrete Profile id and its declared Native Path
        // are the same Registry identifier, so one argument identifies both the
        // compiled profile and the instantiated Repository's Native Path.
        CompiledProfile entry = compiled(repositoryIdAndNativePath);
        if (!"concrete".equals(entry.kind())) {
            throw new AssertionError("expected instantiated kind 'concrete' for '" + repositoryIdAndNativePath
                + "', got '" + entry.kind() + "'");
        }
        if (!"INSTANTIATED_REPOSITORY".equals(entry.status())) {
            throw new AssertionError("expected instantiated status INSTANTIATED_REPOSITORY for '"
                + repositoryIdAndNativePath + "', got '" + entry.status() + "'");
        }
        if (entry.repository() == null) {
            throw new AssertionError("instantiated Concrete Profile '" + repositoryIdAndNativePath
                + "' carries no Repository view");
        }
        if (!repositoryIdAndNativePath.equals(entry.repository().id())) {
            throw new AssertionError("instantiated Repository id '" + entry.repository().id()
                + "' does not match '" + repositoryIdAndNativePath + "'");
        }
        if (!"hosted".equals(entry.repository().kind())) {
            throw new AssertionError("instantiated Repository kind '" + entry.repository().kind()
                + "' is not 'hosted'");
        }
        if (!repositoryIdAndNativePath.equals(entry.repository().nativePath())) {
            throw new AssertionError("instantiated Repository Native Path '" + entry.repository().nativePath()
                + "' does not match '" + repositoryIdAndNativePath + "'");
        }
    }

    @And("the Repository {string} is mountable in the Registry")
    public void repositoryIsMountable(String concreteProfileId) {
        CompiledProfile entry = compiled(concreteProfileId);
        if (entry.repository() == null) {
            throw new AssertionError("instantiated Concrete Profile '" + concreteProfileId
                + "' carries no Repository view");
        }
        if (!entry.repository().mountable()) {
            throw new AssertionError("instantiated Repository '" + concreteProfileId
                + "' is not mountable in the Registry");
        }
    }

    @Given("the Abstract Profile {string} inherits the Concrete Profile {string}")
    public void cyclicAbstractProfileInheritsConcreteProfile(String abstractProfileId, String concreteParentId) {
        String yaml = bundledCyclicProfile(abstractProfileId);
        document = parser.parse(yaml).block();
        if (document == null) {
            throw new AssertionError("the bundled cyclic Abstract Profile '" + abstractProfileId
                + "' did not parse to a typed document");
        }
        if (!(document.profile().kind() instanceof ProfileKind.Abstract)) {
            throw new AssertionError("parsed cyclic profile '" + abstractProfileId + "' is not abstract");
        }
        if (!document.inherits().contains(concreteParentId)) {
            throw new AssertionError("cyclic Abstract Profile '" + abstractProfileId
                + "' does not inherit the Concrete Profile '" + concreteParentId + "': "
                + document.inherits());
        }
    }

    @And("the Concrete Profile {string} inherits the Abstract Profile {string}")
    public void cyclicConcreteProfileInheritsAbstractProfile(String concreteProfileId, String abstractParentId) {
        String yaml = bundledCyclicProfile(concreteProfileId);
        document = parser.parse(yaml).block();
        if (document == null) {
            throw new AssertionError("the bundled cyclic Concrete Profile '" + concreteProfileId
                + "' did not parse to a typed document");
        }
        if (!(document.profile().kind() instanceof ProfileKind.Concrete)) {
            throw new AssertionError("parsed cyclic profile '" + concreteProfileId + "' is not concrete");
        }
        if (!document.inherits().contains(abstractParentId)) {
            throw new AssertionError("cyclic Concrete Profile '" + concreteProfileId
                + "' does not inherit the Abstract Profile '" + abstractParentId + "': "
                + document.inherits());
        }
    }

    @And("the Abstract Profile {string} inherits the Abstract Profile {string}")
    public void cyclicAbstractProfileInheritsAbstractProfile(String abstractProfileId, String abstractParentId) {
        String yaml = bundledCyclicProfile(abstractProfileId);
        document = parser.parse(yaml).block();
        if (document == null) {
            throw new AssertionError("the bundled cyclic Abstract Profile '" + abstractProfileId
                + "' did not parse to a typed document");
        }
        if (!(document.profile().kind() instanceof ProfileKind.Abstract)) {
            throw new AssertionError("parsed cyclic profile '" + abstractProfileId + "' is not abstract");
        }
        if (!document.inherits().contains(abstractParentId)) {
            throw new AssertionError("cyclic Abstract Profile '" + abstractProfileId
                + "' does not inherit the Abstract Profile '" + abstractParentId + "': "
                + document.inherits());
        }
    }

    @When("the Registry compiles the cyclic profile set")
    public void compilesCyclicProfileSet() {
        request = new CompileRequest(List.of(
            "cyclic/docker-hosted",
            "cyclic/docker-group",
            "cyclic/edge-group"));
        response = controller.compile(request).block();
        if (response == null) {
            throw new AssertionError("the Registry produced no response for the cyclic compilation");
        }
        responseBody = response.getBody();
    }

    @Then("the Registry rejects compilation with an inheritance cycle error")
    public void rejectsCompilationWithInheritanceCycleError() {
        if (response.getStatusCode().value() != 409) {
            throw new AssertionError("inheritance cycle was not rejected with 409; got HTTP "
                + response.getStatusCode().value());
        }
        if (!(responseBody instanceof CompileError error)) {
            throw new AssertionError("the rejection body is not a CompileError: "
                + (responseBody == null ? "empty body" : responseBody.getClass().getName()));
        }
        if (!"INHERITANCE_CYCLE".equals(error.error())) {
            throw new AssertionError("expected typed error INHERITANCE_CYCLE, got '" + error.error() + "'");
        }
    }

    @And("no Repository is instantiated from any profile in the cycle")
    public void noRepositoryInstantiatedFromCycle() {
        // The typed rejection is the terminal outcome: the response body is the
        // CompileError, never a successful CompileResponse, so no profile in the
        // cycle can have produced a mounted Repository.
        if (responseBody instanceof CompileResponse) {
            throw new AssertionError("an inheritance cycle must never yield a successful CompileResponse");
        }
        if (responseBody instanceof CompileError) {
            return;
        }
        throw new AssertionError("unexpected response body: "
            + (responseBody == null ? "empty body" : responseBody.getClass().getName()));
    }

    private String bundledProfile(String profileId) {
        String resource = "/profiles/" + profileId + ".yaml";
        try (InputStream in = ProfileCompilationSteps.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new AssertionError("bundled profile resource '" + resource + "' is missing");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new AssertionError("failed to read bundled profile resource '" + resource + "': "
                + failure.getMessage(), failure);
        }
    }

    private String bundledCyclicProfile(String childProfileId) {
        return bundledProfile("cyclic/" + childProfileId);
    }

    private CompiledProfile compiled(String profileId) {
        if (!(responseBody instanceof CompileResponse compiledResponse)) {
            throw new AssertionError("the response body is not a CompileResponse: "
                + (responseBody == null ? "empty body" : responseBody.getClass().getName()));
        }
        for (CompiledProfile entry : compiledResponse.profiles()) {
            if (profileId.equals(entry.id())) {
                return entry;
            }
        }
        throw new AssertionError("compiled profile '" + profileId + "' is absent from the compile response");
    }
}
