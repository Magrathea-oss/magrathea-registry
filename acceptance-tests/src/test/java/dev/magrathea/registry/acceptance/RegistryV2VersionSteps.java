package dev.magrathea.registry.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;

import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.*;

public class RegistryV2VersionSteps {
    private final RegistryV2HttpFixture registry = new RegistryV2HttpFixture();
    private final List<HttpResponse<byte[]>> responses = new ArrayList<>();

    @Given("the Registry V2 API has mounted Repository {string}")
    public void runningRegistry(String repositoryId) throws Exception {
        registry.start();
        registry.requireMounted(repositoryId);
    }

    @When("a client checks both Registry V2 API base paths")
    public void checkVersion() throws Exception {
        for (String path : List.of("/v2", "/v2/")) {
            responses.add(registry.request("GET", path));
        }
    }

    @Then("both API base paths advertise version {string}")
    public void version(String expected) {
        equal(2, responses.size(), "checked API base paths");
        for (var response : responses) {
            status(response, 200);
            equal(expected, header(response, "Docker-Distribution-Api-Version"), "API version");
        }
    }

    @After
    public void cleanup() throws Exception {
        registry.close();
    }
}
