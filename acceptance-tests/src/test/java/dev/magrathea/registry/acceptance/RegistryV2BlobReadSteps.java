package dev.magrathea.registry.acceptance;

import dev.magrathea.registry.application.RepositoryRegistry;
import dev.magrathea.registry.bootstrap.MagratheaRegistryApplication;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.cucumber.java.After;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.web.reactive.context.ReactiveWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/** Blob read acceptance over real HTTP, application composition and filesystem stores. */
public class RegistryV2BlobReadSteps {

    private ConfigurableApplicationContext context;
    private HttpClient client;
    private Path dataDirectory;
    private URI endpoint;
    private String repositoryId;
    private String imagePath;
    private String blobPath;
    private String expectedDigest;
    private byte[] expectedBytes;
    private String mountTarget;
    private HttpResponse<byte[]> download;
    private HttpResponse<byte[]> mount;
    private String otherScope;
    private HttpResponse<byte[]> removal;

    @Given("hosted Repository {string} stores Blob content {string} for image {string}")
    public void storedBlob(String repositoryId, String content, String image) throws Exception {
        this.repositoryId = repositoryId;
        this.imagePath = image;
        Path target = Path.of("target").toAbsolutePath();
        Files.createDirectories(target);
        dataDirectory = Files.createTempDirectory(target, "registry-v2-read-");
        SpringApplication application = new SpringApplication(MagratheaRegistryApplication.class);
        application.setWebApplicationType(WebApplicationType.REACTIVE);
        application.setRegisterShutdownHook(false);
        application.addInitializers(applicationContext -> context = applicationContext);
        application.run("--server.address=127.0.0.1", "--server.port=0",
            "--registry.data-dir=" + dataDirectory, "--spring.main.banner-mode=off");
        context.getBean(RepositoryRegistry.class).find(repositoryId)
            .orElseThrow(() -> new AssertionError("The bundled Repository is not mounted: " + repositoryId));
        int port = ((ReactiveWebServerApplicationContext) context).getWebServer().getPort();
        endpoint = URI.create("http://127.0.0.1:" + port + "/");
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        expectedBytes = content.getBytes(StandardCharsets.UTF_8);
        expectedDigest = publish(repositoryId, image, expectedBytes);
        blobPath = "/v2/" + repositoryId + "/" + image + "/blobs/";
    }

    /**
     * Publishes Blob content through a real upload session and returns its
     * computed Digest. Every upload stays on the local Registry.
     */
    private String publish(String repository, String image, byte[] content) throws Exception {
        String digest = "sha256:" + HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(content));
        HttpResponse<byte[]> start = request("POST",
            endpoint.resolve("/v2/" + repository + "/" + image + "/blobs/uploads/"), new byte[0]);
        assertStatus(start, 202);
        URI location = endpoint.resolve(start.headers().firstValue("Location")
            .orElseThrow(() -> new AssertionError("Upload Location is missing")));
        if (!endpoint.getAuthority().equals(location.getAuthority())
                || !endpoint.getScheme().equals(location.getScheme())) {
            throw new AssertionError("Fixture upload must remain on the local Registry");
        }
        HttpResponse<byte[]> committed = request("PUT", URI.create(location + "?digest=" + digest), content);
        assertStatus(committed, 201);
        String published = committed.headers().firstValue("Docker-Content-Digest").orElse("<missing>");
        if (!digest.equals(published)) {
            throw new AssertionError("Published Blob digest: expected " + digest + ", got " + published);
        }
        return digest;
    }

    @Given("the same Blob content is stored for Repository {string} image {string}")
    public void sameBlobElsewhere(String repository, String image) throws Exception {
        otherScope = repository + "/" + image;
        if (!expectedDigest.equals(publish(repository, image, expectedBytes))) {
            throw new AssertionError("The same content must publish the same content-addressed Digest");
        }
    }

    @When("a Docker client deletes that Blob by its SHA-256 Digest")
    public void deleteBlob() throws Exception {
        removal = request("DELETE", endpoint.resolve(blobPath + expectedDigest), new byte[0]);
    }

    @Then("the Registry accepts the removal without reclaiming the stored content")
    public void blobRemovalAccepted() throws Exception {
        assertStatus(removal, 202);
        if (removal.body().length != 0) {
            throw new AssertionError("Blob removal returned a response body");
        }
        for (String method : List.of("GET", "HEAD")) {
            assertStatus(request(method, endpoint.resolve(blobPath + expectedDigest), new byte[0]), 404);
        }
    }

    @Then("the other Repository still serves the same content by Digest")
    public void otherScopeServesContent() throws Exception {
        HttpResponse<byte[]> served = request("GET",
            endpoint.resolve("/v2/" + otherScope + "/blobs/" + expectedDigest), new byte[0]);
        assertStatus(served, 200);
        if (!Arrays.equals(expectedBytes, served.body())) {
            throw new AssertionError("The other Repository lost the shared Blob content");
        }
        assertDigest(served);
    }

    @Then("a repeated removal of an absent Blob reports BLOB_UNKNOWN without touching another scope")
    public void absentBlobRemoval() throws Exception {
        HttpResponse<byte[]> repeated = request("DELETE", endpoint.resolve(blobPath + expectedDigest), new byte[0]);
        assertStatus(repeated, 404);
        String code = new ObjectMapper().readTree(repeated.body()).path("errors").path(0).path("code").asText();
        if (!"BLOB_UNKNOWN".equals(code)) {
            throw new AssertionError("Absent Blob removal error: expected BLOB_UNKNOWN, got " + code);
        }
        assertStatus(request("GET",
            endpoint.resolve("/v2/" + repositoryId + "/other-image/blobs/" + expectedDigest), new byte[0]), 404);
        assertStatus(request("GET",
            endpoint.resolve("/v2/" + otherScope + "/blobs/" + expectedDigest), new byte[0]), 200);
    }

    @Then("a malformed Digest address is rejected as an invalid path")
    public void malformedDigestAddress() throws Exception {
        HttpResponse<byte[]> invalid = request("DELETE", endpoint.resolve(blobPath + "not-a-digest"), new byte[0]);
        assertStatus(invalid, 400);
        String code = new ObjectMapper().readTree(invalid.body()).path("error").asText();
        if (!"INVALID_PATH".equals(code)) {
            throw new AssertionError("Malformed Digest error: expected INVALID_PATH, got " + code);
        }
    }

    @When("a Docker client downloads that Blob by its SHA-256 Digest")
    public void downloadBlob() throws Exception {
        download = request("GET", endpoint.resolve(blobPath + expectedDigest), new byte[0]);
    }

    @Then("the Registry responds 200 with the original Blob bytes and its computed Digest")
    public void downloadedBlob() {
        assertStatus(download, 200);
        if (!Arrays.equals(expectedBytes, download.body())) {
            throw new AssertionError("Downloaded Blob bytes differ from the stored content");
        }
        if (!download.headers().firstValue("Content-Type").orElse("")
                .equals("application/octet-stream")) {
            throw new AssertionError("Blob response is not application/octet-stream");
        }
        assertDigest(download);
    }

    @Then("HEAD finds the same Blob with its Digest while GET and HEAD reject an absent Digest")
    public void blobProbes() throws Exception {
        HttpResponse<byte[]> head = request("HEAD", endpoint.resolve(blobPath + expectedDigest), new byte[0]);
        assertStatus(head, 200);
        assertDigest(head);
        if (!Integer.toString(expectedBytes.length).equals(head.headers().firstValue("Content-Length").orElse(""))) {
            throw new AssertionError("HEAD Content-Length must describe the stored Blob, not an empty response");
        }
        if (!"application/octet-stream".equals(head.headers().firstValue("Content-Type").orElse(""))) {
            throw new AssertionError("HEAD must report the Blob media type");
        }
        if (head.body().length != 0) {
            throw new AssertionError("HEAD returned a response body");
        }
        String absentDigest = "sha256:" + "0".repeat(64);
        if (absentDigest.equals(expectedDigest)) {
            throw new AssertionError("The absent fixture Digest collides with the stored Blob");
        }
        URI absent = endpoint.resolve(blobPath + absentDigest);
        assertStatus(request("GET", absent, new byte[0]), 404);
        HttpResponse<byte[]> missingHead = request("HEAD", absent, new byte[0]);
        assertStatus(missingHead, 404);
        if (missingHead.body().length != 0) {
            throw new AssertionError("HEAD for an absent Blob returned a response body");
        }
    }

    @When("a Docker client mounts that Blob from its source Repository into Repository {string} image {string}")
    public void mountStoredBlob(String targetRepository, String targetImage) throws Exception {
        mount(repositoryId + "/" + imagePath, targetRepository, targetImage, expectedDigest);
    }

    @When("a Docker client mounts {string} from {string} into Repository {string} image {string}")
    public void mountDigest(String digest, String sourceName, String targetRepository, String targetImage)
            throws Exception {
        mount(sourceName, targetRepository, targetImage, digest);
    }

    private void mount(String sourceName, String targetRepository, String targetImage, String digest)
            throws Exception {
        mountTarget = targetRepository + "/" + targetImage;
        mount = request("POST", endpoint.resolve("/v2/" + mountTarget + "/blobs/uploads/?mount="
            + digest + "&from=" + sourceName), new byte[0]);
    }

    @Then("the Registry responds 201 with the mounted Blob Digest and canonical Location")
    public void mountedBlob() {
        assertStatus(mount, 201);
        assertDigest(mount);
        String expectedLocation = "/v2/" + mountTarget + "/blobs/" + expectedDigest;
        String location = mount.headers().firstValue("Location").orElse("<missing>");
        if (!expectedLocation.equals(location)) {
            throw new AssertionError("Mounted Blob Location: expected " + expectedLocation + ", got " + location);
        }
    }

    @Then("the mounted Blob returns the original bytes while the source Repository keeps its own reference")
    public void mountedBlobIsolation() throws Exception {
        HttpResponse<byte[]> mounted = request("GET",
            endpoint.resolve("/v2/" + mountTarget + "/blobs/" + expectedDigest), new byte[0]);
        assertStatus(mounted, 200);
        if (!Arrays.equals(expectedBytes, mounted.body())) {
            throw new AssertionError("Mounted Blob bytes differ from the source content");
        }
        assertDigest(mounted);
        HttpResponse<byte[]> original = request("GET", endpoint.resolve(blobPath + expectedDigest), new byte[0]);
        assertStatus(original, 200);
        if (!Arrays.equals(expectedBytes, original.body())) {
            throw new AssertionError("The source Repository lost its own Blob reference");
        }
        String targetRepository = mountTarget.substring(0, mountTarget.indexOf('/'));
        HttpResponse<byte[]> otherImage = request("GET",
            endpoint.resolve("/v2/" + targetRepository + "/other-image/blobs/" + expectedDigest), new byte[0]);
        assertStatus(otherImage, 404);
    }

    @Then("the Registry starts an ordinary Upload Session without publishing the Blob")
    public void mountFallback() throws Exception {
        assertStatus(mount, 202);
        String id = mount.headers().firstValue("Docker-Upload-UUID").orElse("<missing>");
        String expectedLocation = "/v2/" + mountTarget + "/blobs/uploads/" + id;
        String location = mount.headers().firstValue("Location").orElse("<missing>");
        if (id.equals("<missing>") || !expectedLocation.equals(location)) {
            throw new AssertionError("Mount fallback did not start an ordinary Upload Session: " + location);
        }
        HttpResponse<byte[]> absent = request("GET",
            endpoint.resolve("/v2/" + mountTarget + "/blobs/" + expectedDigest), new byte[0]);
        assertStatus(absent, 404);
    }

    @After
    public void cleanup() throws IOException {
        try {
            if (client != null) {
                client.close();
            }
        } finally {
            try {
                if (context != null) {
                    context.close();
                }
            } finally {
                if (dataDirectory != null) {
                    try (var paths = Files.walk(dataDirectory)) {
                        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                            Files.delete(path);
                        }
                    }
                }
            }
        }
    }

    private transient HttpResponse<byte[]> resumed;
    private transient int resumeOffset;

    @When("a Docker client resumes that Blob download from byte {int}")
    public void resumeBlobDownload(int from) throws Exception {
        resumeOffset = from;
        resumed = ranged("GET", endpoint.resolve(blobPath + expectedDigest), "bytes=" + from + "-");
    }

    @Then("the Registry responds {int} with the remaining Blob bytes and the stored total in Content-Range")
    public void partialBlobDownload(int status) {
        assertStatus(resumed, status);
        assertHeader(resumed, "Content-Range", "bytes " + resumeOffset + "-" + (expectedBytes.length - 1)
            + "/" + expectedBytes.length);
        assertHeader(resumed, "Content-Length", String.valueOf(expectedBytes.length - resumeOffset));
        byte[] tail = Arrays.copyOfRange(expectedBytes, resumeOffset, expectedBytes.length);
        if (!Arrays.equals(tail, resumed.body())) {
            throw new AssertionError("Partial Blob bytes differ from the stored content: served "
                + resumed.body().length + " of " + tail.length + " expected bytes");
        }
    }

    @And("the Registry reports the Blob Digest and the Blob media type for the partial response")
    public void partialBlobIdentity() {
        assertDigest(resumed);
        assertHeader(resumed, "Content-Type", "application/octet-stream");
    }

    @And("the Registry answers an unsatisfiable Blob byte range with the stored total")
    public void unsatisfiableBlobRange() throws Exception {
        HttpResponse<byte[]> response = ranged("GET", endpoint.resolve(blobPath + expectedDigest),
            "bytes=" + (expectedBytes.length + 79L) + "-");
        assertStatus(response, 416);
        assertHeader(response, "Content-Range", "bytes */" + expectedBytes.length);
        if (response.body().length != 0) {
            throw new AssertionError("A 416 Blob response carried a body of " + response.body().length
                + " bytes");
        }
    }

    @And("the Registry serves the whole Blob when the client resumes without a valid byte range")
    public void wholeBlobOnMalformedRange() throws Exception {
        HttpResponse<byte[]> response = ranged("GET", endpoint.resolve(blobPath + expectedDigest),
            "bytes=garbage");
        assertStatus(response, 200);
        if (!Arrays.equals(expectedBytes, response.body())) {
            throw new AssertionError("An ignored malformed Range did not serve the whole Blob");
        }
        assertDigest(response);
    }

    /**
     * Sends a request that carries one extra header. The Range header is the only
     * per-request header these assertions need, and the request stays on the local
     * Registry.
     */
    private HttpResponse<byte[]> ranged(String method, URI uri, String range) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/octet-stream")
            .header("Range", range)
            .method(method, HttpRequest.BodyPublishers.noBody())
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private void assertHeader(HttpResponse<byte[]> response, String name, String expected) {
        String actual = response.headers().firstValue(name).orElse("<missing>");
        if (!expected.equals(actual)) {
            throw new AssertionError("Blob " + name + ": expected " + expected + ", got " + actual);
        }
    }

    private HttpResponse<byte[]> request(String method, URI uri, byte[] body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/octet-stream")
            .method(method, body.length == 0 ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private void assertStatus(HttpResponse<byte[]> response, int expected) {
        if (response.statusCode() != expected) {
            throw new AssertionError("Expected HTTP " + expected + " from " + response.uri()
                + ", got " + response.statusCode() + ": "
                + new String(response.body(), StandardCharsets.UTF_8));
        }
    }

    private void assertDigest(HttpResponse<byte[]> response) {
        String actual = response.headers().firstValue("Docker-Content-Digest").orElse("<missing>");
        if (!expectedDigest.equals(actual)) {
            throw new AssertionError(response.request().method() + " expected Docker-Content-Digest "
                + expectedDigest + ", got " + actual);
        }
    }
}
