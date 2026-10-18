package dev.magrathea.registry.acceptance;

import dev.magrathea.registry.bootstrap.MagratheaRegistryApplication;
import dev.magrathea.registry.application.RepositoryRegistry;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Test-only, scenario-owned real HTTP boundary. No production beans are replaced. */
final class RegistryV2HttpFixture implements AutoCloseable {
    private ConfigurableApplicationContext context;
    private HttpClient client;
    private Path dataDirectory;
    private URI endpoint;
    private final List<String> extraProperties = new ArrayList<>();

    /**
     * Adds a runtime property to the application this fixture starts, before
     * {@code start()} runs. Used by scenarios that qualify a configuration-governed
     * limit, such as the declared artifact upload capacity and the in-memory request
     * body size a streamed publication must exceed.
     */
    void withProperty(String name, String value) {
        extraProperties.add("--" + name + "=" + value);
    }

    void withoutProperty(String name) {
        extraProperties.removeIf(property -> property.startsWith("--" + name + "="));
    }

    void start() throws IOException {
        Path target = Path.of("target").toAbsolutePath();
        Files.createDirectories(target);
        dataDirectory = Files.createTempDirectory(target, "registry-v2-http-");
        startApplication();
    }

    /**
     * The data directory this fixture started the Registry over, so a scenario that
     * qualifies staging retention can inspect what is left on disk. Test-only view of
     * scenario-owned state; no production bean is replaced.
     */
    java.nio.file.Path dataDirectory() {
        return dataDirectory;
    }

    <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    void requireMounted(String repositoryId) {
        context.getBean(RepositoryRegistry.class).find(repositoryId)
            .orElseThrow(() -> new AssertionError("Repository was not mounted: " + repositoryId));
    }

    void requireSigningMode(String repositoryId, String expectedMode) {
        String actualMode = context.getBean(RepositoryRegistry.class).find(repositoryId)
            .orElseThrow(() -> new AssertionError("Repository was not mounted: " + repositoryId))
            .signingPolicy().mode();
        equal(expectedMode, actualMode, "Repository signing mode");
    }

    void restart() {
        closeRuntime();
        startApplication();
    }

    private void startApplication() {
        SpringApplication application = new SpringApplication(MagratheaRegistryApplication.class);
        application.setWebApplicationType(WebApplicationType.REACTIVE);
        application.setRegisterShutdownHook(false);
        application.addInitializers(observed -> context = observed);
        List<String> arguments = new ArrayList<>(List.of(
            "--server.address=127.0.0.1", "--server.port=0",
            "--registry.data-dir=" + dataDirectory, "--spring.main.banner-mode=off",
            "--logging.level.root=ERROR"));
        arguments.addAll(extraProperties);
        application.run(arguments.toArray(String[]::new));
        int port = ((ReactiveWebServerApplicationContext) context).getWebServer().getPort();
        endpoint = URI.create("http://127.0.0.1:" + port + "/");
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    HttpResponse<byte[]> request(String method, String path, byte[] body, String... headers) throws Exception {
        URI uri = endpoint.resolve(path);
        if (!endpoint.getAuthority().equals(uri.getAuthority())
                || !endpoint.getScheme().equals(uri.getScheme())) {
            throw new AssertionError("Request would leave the local Registry: " + uri);
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
            .method(method, body.length == 0 ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        if (headers.length != 0) {
            builder.headers(headers);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    HttpResponse<byte[]> request(String method, String path) throws Exception {
        return request(method, path, new byte[0]);
    }

    CompletableFuture<HttpResponse<byte[]>> requestAsync(String method, String path, byte[] body,
            String... headers) {
        URI uri = endpoint.resolve(path);
        if (!endpoint.getAuthority().equals(uri.getAuthority())
                || !endpoint.getScheme().equals(uri.getScheme())) {
            throw new AssertionError("Request would leave the local Registry: " + uri);
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
            .method(method, body.length == 0 ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        if (headers.length != 0) {
            builder.headers(headers);
        }
        return client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /**
     * Sends a file-backed request body without reading it into the test JVM heap. This is
     * execution infrastructure for explicit large-content Cucumber qualifications; ordinary
     * scenarios keep the byte-array overload above because their documents are intentionally
     * small.
     */
    HttpResponse<byte[]> request(String method, String path, Duration timeout,
            String... headers) throws Exception {
        URI uri = endpoint.resolve(path);
        if (!endpoint.getAuthority().equals(uri.getAuthority())
                || !endpoint.getScheme().equals(uri.getScheme())) {
            throw new AssertionError("Request would leave the local Registry: " + uri);
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(timeout)
            .method(method, HttpRequest.BodyPublishers.noBody());
        if (headers.length != 0) {
            builder.headers(headers);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    HttpResponse<byte[]> request(String method, String path, Path body, Duration timeout,
            String... headers) throws Exception {
        URI uri = endpoint.resolve(path);
        if (!endpoint.getAuthority().equals(uri.getAuthority())
                || !endpoint.getScheme().equals(uri.getScheme())) {
            throw new AssertionError("Request would leave the local Registry: " + uri);
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(timeout)
            .method(method, HttpRequest.BodyPublishers.ofFile(body));
        if (headers.length != 0) {
            builder.headers(headers);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /**
     * Streams a response into a scenario-owned file, so a qualification can verify content
     * much larger than its configured heap without turning the test harness into a buffer.
     */
    HttpResponse<Path> download(String path, Path destination, Duration timeout,
            String... headers) throws Exception {
        URI uri = endpoint.resolve(path);
        if (!endpoint.getAuthority().equals(uri.getAuthority())
                || !endpoint.getScheme().equals(uri.getScheme())) {
            throw new AssertionError("Request would leave the local Registry: " + uri);
        }
        Files.deleteIfExists(destination);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(timeout).GET();
        if (headers.length != 0) {
            builder.headers(headers);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofFile(destination));
    }

    String publishBlob(String name, byte[] bytes) throws Exception {
        HttpResponse<byte[]> start = request("POST", "/v2/" + name + "/blobs/uploads/");
        status(start, 202);
        String digest = digest(bytes);
        HttpResponse<byte[]> committed = request("PUT", header(start, "Location") + "?digest=" + digest,
            bytes, "Content-Type", "application/octet-stream");
        status(committed, 201);
        equal(digest, header(committed, "Docker-Content-Digest"), "published Blob digest");
        return digest;
    }

    static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    static String digest(byte[] bytes) throws Exception {
        return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    static void status(HttpResponse<byte[]> response, int expected) {
        if (response.statusCode() != expected) {
            throw new AssertionError(response.request().method() + " " + response.uri()
                + ": expected HTTP " + expected + ", got " + response.statusCode()
                + ": " + new String(response.body(), StandardCharsets.UTF_8));
        }
    }

    static String header(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name)
            .orElseThrow(() -> new AssertionError(response.request().method() + " missing header " + name));
    }

    static void equal(Object expected, Object actual, String label) {
        if (!expected.equals(actual)) {
            throw new AssertionError(label + ": expected " + expected + ", got " + actual);
        }
    }

    private void closeRuntime() {
        try {
            if (client != null) {
                client.close();
                client = null;
            }
        } finally {
            if (context != null) {
                context.close();
                context = null;
            }
        }
    }

    @Override
    public void close() throws IOException {
        try {
            closeRuntime();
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
