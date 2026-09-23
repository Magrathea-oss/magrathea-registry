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
    private transient HttpResponse<byte[]> resolvedRange;

    @When("a Hugging Face client resumes the model file download of {string} in Repository {string} from byte {int}")
    public void clientResumesModelFileDownload(String file, String repository, int from) throws Exception {
        // The scenario names no revision, so the resolve layout is exercised at the revision the
        // Registry resolves today.
        this.revision = "main";
        resolvedRange = registry.request("GET", resolveUrl(file), new byte[0], "Range", "bytes=" + from + "-");
    }

    @Then("the resolve route answers {int} with the range bytes {int}-{int} of {int}")
    public void resolveRouteAnswersRange(int status, int from, int to, int total) {
        status(resolvedRange, status);
        equal("bytes " + from + "-" + to + "/" + total, header(resolvedRange, "Content-Range"),
            "resolve Content-Range");
        equal(String.valueOf(to - from + 1), header(resolvedRange, "Content-Length"),
            "resolve Content-Length");
    }

    @And("the resolve route serves the resumed model file bytes unchanged")
    public void resolveRouteServesResumedBytesUnchanged() {
        serveSpanReportedBy(resolvedRange, "resumed model file byte range");
    }

    @And("the resolve route reports the model file digest in the ETag header and the revision in the X-Repo-Commit header")
    public void resolveRouteReportsIdentityHeaders() throws Exception {
        equal(quotedDigest(publishedBytes), header(resolvedRange, "ETag"), "resumed model file ETag");
        equal("main", header(resolvedRange, "X-Repo-Commit"), "resumed model file X-Repo-Commit");
    }

    @And("the resolve route reports the bounded model file range bytes {int}-{int} of {int} and the last {int} bytes as separate ranges")
    public void resolveRouteReportsBoundedAndSuffixRanges(int from, int to, int total, int suffix)
            throws Exception {
        HttpResponse<byte[]> bounded = registry.request("GET", resolveUrl("config.json"), new byte[0],
            "Range", "bytes=" + from + "-" + to);
        status(bounded, 206);
        equal("bytes " + from + "-" + to + "/" + total, header(bounded, "Content-Range"),
            "bounded Content-Range");
        equal(String.valueOf(to - from + 1), header(bounded, "Content-Length"), "bounded Content-Length");
        serveSpanReportedBy(bounded, "bounded model file byte range");

        int start = publishedBytes.length - suffix;
        HttpResponse<byte[]> tail = registry.request("GET", resolveUrl("config.json"), new byte[0],
            "Range", "bytes=-" + suffix);
        status(tail, 206);
        equal("bytes " + start + "-" + (publishedBytes.length - 1) + "/" + publishedBytes.length,
            header(tail, "Content-Range"), "suffix Content-Range");
        equal(String.valueOf(suffix), header(tail, "Content-Length"), "suffix Content-Length");
        serveSpanReportedBy(tail, "suffix model file byte range");
    }

    @And("the resolve route answers an unsatisfiable model file byte range with the stored total")
    public void resolveRouteAnswersUnsatisfiableRange() throws Exception {
        HttpResponse<byte[]> unsatisfiable = registry.request("GET", resolveUrl("config.json"), new byte[0],
            "Range", "bytes=100-");
        status(unsatisfiable, 416);
        equal("bytes */" + publishedBytes.length, header(unsatisfiable, "Content-Range"),
            "416 Content-Range");
    }

    @And("the resolve route serves the whole model file when the client resumes without a valid byte range")
    public void resolveRouteServesWholeModelFileOnMalformedRange() throws Exception {
        HttpResponse<byte[]> whole = registry.request("GET", resolveUrl("config.json"), new byte[0],
            "Range", "bytes=garbage");
        status(whole, 200);
        equal(String.valueOf(publishedBytes.length), header(whole, "Content-Length"), "whole Content-Length");
        assertUnchanged(whole.body(), publishedBytes, "whole model file");
    }

    /**
     * The served body has to equal the span its own Content-Range names, so the
     * assertion follows the wire report rather than a literal of the scenario.
     */
    private void serveSpanReportedBy(HttpResponse<byte[]> response, String label) {
        String reported = header(response, "Content-Range");
        java.util.regex.Matcher matcher = java.util.regex.Pattern
            .compile("bytes (\\d+)-(\\d+)/(\\d+)").matcher(String.valueOf(reported));
        if (!matcher.matches()) {
            throw new AssertionError("no byte range reported for the " + label + ": " + reported);
        }
        int start = Integer.parseInt(matcher.group(1));
        int end = Integer.parseInt(matcher.group(2));
        equal(String.valueOf(publishedBytes.length), matcher.group(3), label + " total");
        assertUnchanged(response.body(), Arrays.copyOfRange(publishedBytes, start, end + 1), label);
    }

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
