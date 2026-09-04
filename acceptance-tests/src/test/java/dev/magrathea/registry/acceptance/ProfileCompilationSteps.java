package dev.magrathea.registry.acceptance;

import dev.magrathea.registry.api.adapter.CompileError;
import dev.magrathea.registry.api.adapter.CompileRequest;
import dev.magrathea.registry.api.adapter.CompileResponse;
import dev.magrathea.registry.api.adapter.ProfileCompilationController;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import io.cucumber.java.Before;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.springframework.http.ResponseEntity;
import reactor.core.publisher.Mono;

/**
 * Cucumber glue for the REQ-PRO-001 scenario "Reject an unknown profile
 * identifier with a typed invalid-request outcome"
 * ({@code features/profile-compilation.feature}).
 *
 * <p>Story BDD validation wires the real inbound adapter
 * ({@link ProfileCompilationController}) in-process with the real profile
 * parser port implementation ({@link SnakeYamlProfileParser}) and the real
 * application use case ({@link ProfileCompilationService}) — no HTTP server,
 * no Spring context, and no fake production state. Every assertion checks
 * observed behavior: the HTTP 400 response, the typed {@code INVALID_REQUEST}
 * error naming the unknown profile id, and the absence of any successful
 * compilation outcome (no {@code VALIDATED_ABSTRACT} / no instantiated
 * Repository).</p>
 *
 * <p>The returned {@link Mono} is completed on the test thread (the same
 * test-side subscription idiom MavenHostedSteps already uses); production
 * chains never block or subscribe.</p>
 */
public class ProfileCompilationSteps {

    private ProfileCompilationController controller;
    private CompileRequest request;
    private ResponseEntity<Object> response;
    private Object responseBody;

    @Before
    public void setup() {
        ProfileYamlParser parser = new SnakeYamlProfileParser();
        ProfileCompilationService service = new ProfileCompilationService();
        controller = new ProfileCompilationController(parser, service);
        request = null;
        response = null;
        responseBody = null;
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
}
