package dev.magrathea.registry.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.*;

/**
 * Cucumber glue for {@code features/huggingface-hosted.feature} (REQ-HF-001).
 *
 * <p>Story BDD validation drives the real application composition over real HTTP
 * through the scenario-owned fixture: the bundled concrete profiles are mounted by
 * the real startup composer, the publisher stores the model file through the hosted
 * artifact route, and the client resolves the revision through the resolve layout.
 * No fake or in-memory production state is used; every assertion checks observed
 * behavior.</p>
 */
public class HuggingFaceHostedSteps {

    private final RegistryV2HttpFixture registry = new RegistryV2HttpFixture();
    private boolean started;
    private String repositoryId;
    private String publishedPath;
    private byte[] publishedBytes;
    private String revision;
    private HttpResponse<byte[]> resolveRead;
    private HttpResponse<byte[]> resolveHead;

    @Given("Repository {string} publishes the model file {string}")
    public void publishesModelFile(String repository, String path) throws Exception {
        repositoryId = repository;
        publishedPath = path;
        publishedBytes = bytes("magrathea-registry-huggingface-model");
        publish(path, publishedBytes);
    }

    @When("a Hugging Face client resolves revision {string} of the model file {string} in Repository {string}")
    public void clientResolvesRevision(String revision, String file, String repository) throws Exception {
        this.revision = revision;
        requireStarted();
        resolveHead = registry.request("HEAD", resolveUrl(file));
        resolveRead = registry.request("GET", resolveUrl(file));
    }

    @Then("the Registry serves the published model file bytes unchanged")
    public void servesModelFileBytesUnchanged() {
        status(resolveRead, 200);
        assertUnchanged(resolveRead.body(), publishedBytes, "model file");
    }

    @And("the Registry reports the model file digest in the ETag header")
    public void reportsModelFileDigest() throws Exception {
        equal(quotedDigest(publishedBytes), header(resolveRead, "ETag"), "GET model file ETag");
        equal(quotedDigest(publishedBytes), header(resolveHead, "ETag"), "HEAD model file ETag");
    }

    @And("the Registry reports the model file content length")
    public void reportsModelFileContentLength() {
        equal(String.valueOf(publishedBytes.length), header(resolveRead, "Content-Length"),
            "GET model file Content-Length");
        equal(String.valueOf(publishedBytes.length), header(resolveHead, "Content-Length"),
            "HEAD model file Content-Length");
    }

    @And("the Registry reports the revision in the X-Repo-Commit header")
    public void reportsRevision() {
        equal(revision, header(resolveRead, "X-Repo-Commit"), "GET X-Repo-Commit");
        equal(revision, header(resolveHead, "X-Repo-Commit"), "HEAD X-Repo-Commit");
    }

    @And("a request for a model file that is not published returns 404")
    public void absentModelFileReturnsNotFound() throws Exception {
        String absent = resolveUrl("weights/magrathea-absent.safetensors");
        status(registry.request("HEAD", absent), 404);
        status(registry.request("GET", absent), 404);
    }

    @And("a request for a revision that is not the default revision returns 404")
    public void unsupportedRevisionReturnsNotFound() throws Exception {
        String other = repositoryId + "/" + resolvePrefix() + "/resolve/v1.0.0/" + resolveFile();
        status(registry.request("HEAD", other), 404);
        status(registry.request("GET", other), 404);
    }

    @And("a Repository that is not mounted returns 404 instead of a server error for the resolve layout")
    public void unmountedRepositoryReturnsNotFound() throws Exception {
        String absent = "/absent-releases/" + resolvePrefix() + "/resolve/main/" + resolveFile();
        status(registry.request("HEAD", absent), 404);
        status(registry.request("GET", absent), 404);
    }

    /**
     * Stores the model file through the hosted artifact route at the Native Path
     * the resolve layout addresses, so the published bytes are exactly the bytes
     * the client must be served.
     */
    private void publish(String path, byte[] content) throws Exception {
        requireStarted();
        HttpResponse<byte[]> response = registry.request("PUT",
            "/repository/" + repositoryId + "/" + path, content,
            "Content-Type", "application/octet-stream");
        status(response, 201);
    }

    private void requireStarted() throws Exception {
        if (!started) {
            registry.start();
            registry.requireMounted(repositoryId);
            started = true;
        }
    }

    /**
     * Derives the resolve layout address from the published Native Path
     * {@code {org}/{model}/files/{path}}: the first two segments are the org and
     * the model, the third segment is the {@code files} marker, and the remaining
     * segments are the file path within the model.
     */
    private String resolveUrl(String file) {
        return "/" + repositoryId + "/" + resolvePrefix() + "/resolve/" + revision + "/" + file;
    }

    private String resolvePrefix() {
        List<String> segments = Arrays.stream(publishedPath.split("/")).toList();
        if (segments.size() < 4 || !"files".equals(segments.get(2))) {
            throw new AssertionError("published model file path must be {org}/{model}/files/{path}: "
                + publishedPath);
        }
        return segments.get(0) + "/" + segments.get(1);
    }

    private String resolveFile() {
        List<String> segments = Arrays.stream(publishedPath.split("/")).toList();
        return String.join("/", segments.subList(3, segments.size()));
    }

    private String quotedDigest(byte[] content) throws Exception {
        return "\"" + HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(content)) + "\"";
    }

    private void assertUnchanged(byte[] served, byte[] published, String label) {
        if (!Arrays.equals(served, published)) {
            throw new AssertionError("served " + label + " bytes differ from the published bytes");
        }
    }

    @After
    public void cleanup() throws Exception {
        registry.close();
    }
}
