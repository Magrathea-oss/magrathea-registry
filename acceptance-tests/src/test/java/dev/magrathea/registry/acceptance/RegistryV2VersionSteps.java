package dev.magrathea.registry.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.*;

public class RegistryV2VersionSteps {
    private final RegistryV2HttpFixture registry = new RegistryV2HttpFixture();
    private final List<HttpResponse<byte[]>> responses = new ArrayList<>();
    private HttpResponse<byte[]> catalog;
    private final List<HttpResponse<byte[]>> catalogPages = new ArrayList<>();
    private HttpResponse<byte[]> repositoryResponse;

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

    @When("a client lists the Registry catalog")
    public void listCatalog() throws Exception {
        catalog = registry.request("GET", "/v2/_catalog");
    }

    @Then("the catalog lists only Repositories declaring the Registry V2 capability")
    public void catalogRepositories() throws Exception {
        status(catalog, 200);
        List<String> listed = listedRepositories(catalog);
        equal(false, listed.isEmpty(), "non-empty catalog");
        equal(listed.size(), Set.copyOf(listed).size(), "each Repository listed once");
        equal(listed.stream().sorted().toList(), listed, "lexical Repository order");
        equal(List.of("docker-releases", "oci-releases"), listed,
            "catalog includes only hosted Repositories with Registry V2 capability");
        for (String repository : listed) {
            registry.requireMounted(repository);
        }
    }

    @Then("the catalog pages with a bounded continuation")
    public void catalogPages() throws Exception {
        HttpResponse<byte[]> first = registry.request("GET", "/v2/_catalog?n=1");
        catalogPages.add(first);
        status(first, 200);
        List<String> listed = listedRepositories(first);
        equal(1, listed.size(), "bounded catalog page");
        String link = header(first, "Link");
        equal("</v2/_catalog?n=1&last=" + listed.getFirst() + ">; rel=\"next\"", link,
            "catalog continuation Link");
        catalogPages.add(registry.request("GET", link.substring(1, link.indexOf('>'))));
        status(catalogPages.getLast(), 200);
        List<String> next = listedRepositories(catalogPages.getLast());
        equal(false, next.isEmpty(), "non-empty next catalog page");
        equal(false, next.getFirst().equals(listed.getFirst()), "continuation advances the catalog");
        status(registry.request("GET", "/v2/_catalog?n=0"), 400);
        status(registry.request("GET", "/v2/_catalog?n=1001"), 400);
    }

    @When("a client sends {string} to Registry V2 path {string}")
    public void requestRepositoryOperation(String method, String path) throws Exception {
        repositoryResponse = registry.request(method, "/v2/" + path);
    }

    @Then("the Registry responds {int} with Docker error code {string}")
    public void repositoryError(int expectedStatus, String expectedCode) throws Exception {
        status(repositoryResponse, expectedStatus);
        var errors = new ObjectMapper().readTree(repositoryResponse.body()).path("errors");
        equal(1, errors.size(), "Docker protocol error count");
        equal(expectedCode, errors.get(0).path("code").asText(), "Docker protocol error code");
    }

    private List<String> listedRepositories(HttpResponse<byte[]> response) throws Exception {
        List<String> listed = new ArrayList<>();
        new ObjectMapper().readTree(response.body()).path("repositories")
            .forEach(repository -> listed.add(repository.asText()));
        return listed;
    }

    @After
    public void cleanup() throws Exception {
        registry.close();
    }
}
