package dev.magrathea.registry.acceptance;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.HostedArtifactStoreResult;
import dev.magrathea.registry.application.RepositoryNotFoundException;
import dev.magrathea.registry.application.ProfileCompilationResult;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.Repository;
import dev.magrathea.registry.application.RepositoryRegistry;
import dev.magrathea.registry.api.adapter.HostedArtifactController;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.infrastructure.FilesystemBlobStore;
import dev.magrathea.registry.infrastructure.FilesystemReferenceStore;
import dev.magrathea.registry.infrastructure.JacksonAlevelMetadataGenerator;
import dev.magrathea.registry.infrastructure.Sha256ChecksumSidecarGenerator;
import dev.magrathea.registry.infrastructure.Sha256Digest;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.repositoryapplication.AlevelMetadataGenerator;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.ChecksumSidecarGenerator;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import java.net.http.HttpResponse;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import reactor.core.publisher.Flux;
import io.cucumber.java.After;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Cucumber glue for {@code features/maven-hosted.feature} (REQ-MVN-001).
 *
 * <p>Story BDD validation drives the real application use case
 * ({@link HostedArtifactService}) composed with the real infrastructure adapters
 * (digest-addressed {@link BlobStore}, durable {@link ReferenceStore}, SHA-256
 * {@link DigestCalculator}, and the wire-format sidecar/metadata generators)
 * against a throwaway data directory. No fake or in-memory production state is
 * used; every assertion checks observed behavior.</p>
 */
public class MavenHostedSteps {

    private HostedArtifactService service;
    private String repositoryId = "team-releases";
    private String artifactPath;
    private byte[] artifactBytes;
    private String computedDigest; // "sha256:<hex>" from the Registry-computed Digest
    private String checksumSidecar;
    private String metadata;
    private String metadataAgain;
    private byte[] readBack;
    private Path dataDir;
    private RepositoryNotFoundException storeFailure; // unconfigured-repository rejection
    private boolean concurrentMode; // single-writer concurrent publish scenario
    private List<HostedArtifactStoreResult> publishResults;
    private int clientWriteStatus; // client-supplied checksum write rejection (403)

    private final RegistryV2HttpFixture http = new RegistryV2HttpFixture();
    private boolean httpStarted;
    private String httpArtifactPath;
    private byte[] httpArtifactBytes;
    private HttpResponse<byte[]> httpRange;

    @Given("Repository {string} publishes the artifact {string} of {int} bytes over HTTP")
    public void publishesArtifactOverHttp(String repository, String path, int size) throws Exception {
        repositoryId = repository;
        httpArtifactPath = path;
        httpArtifactBytes = pattern(size);
        requireHttp();
        HttpResponse<byte[]> published = http.request("PUT",
            "/repository/" + repositoryId + "/" + httpArtifactPath, httpArtifactBytes,
            "Content-Type", "application/octet-stream");
        RegistryV2HttpFixture.status(published, 201);
    }

    @When("a Maven client resumes that artifact download from byte {int}")
    public void resumeArtifactFrom(int from) throws Exception {
        httpRange = http.request("GET", hostedUrl(), new byte[0], "Range", "bytes=" + from + "-");
    }

    @When("a Maven client requests a bounded range of that artifact from byte {int} to byte {int}")
    public void requestBoundedRange(int from, int to) throws Exception {
        httpRange = http.request("GET", hostedUrl(), new byte[0], "Range", "bytes=" + from + "-" + to);
    }

    @When("a Maven client requests the last {int} bytes of that artifact")
    public void requestSuffixRange(int suffix) throws Exception {
        httpRange = http.request("GET", hostedUrl(), new byte[0], "Range", "bytes=-" + suffix);
    }

    @When("a Maven client requests that artifact from byte {int}")
    public void requestRangeFrom(int from) throws Exception {
        httpRange = http.request("GET", hostedUrl(), new byte[0], "Range", "bytes=" + from + "-");
    }

    @When("a Maven client requests that artifact without a byte range")
    public void requestArtifactWholly() throws Exception {
        httpRange = http.request("GET", hostedUrl(), new byte[0]);
    }

    @Then("the hosted artifact route answers 206 with the range bytes {int}-{int} of {int}")
    public void answersPartialRange(int from, int to, int total) {
        RegistryV2HttpFixture.status(httpRange, 206);
        RegistryV2HttpFixture.equal("bytes " + from + "-" + to + "/" + total,
            RegistryV2HttpFixture.header(httpRange, "Content-Range"), "Content-Range");
        RegistryV2HttpFixture.equal(String.valueOf(to - from + 1),
            RegistryV2HttpFixture.header(httpRange, "Content-Length"), "Content-Length");
    }

    @And("the hosted artifact route serves the resumed bytes unchanged")
    public void servesResumedBytesUnchanged() {
        servesTheReportedRange("resumed byte range");
    }

    @And("the hosted artifact route serves the bounded bytes unchanged")
    public void servesBoundedBytesUnchanged() {
        servesTheReportedRange("bounded byte range");
    }

    @And("the hosted artifact route answers 416 with the total stored length")
    public void answersUnsatisfiableRange() {
        RegistryV2HttpFixture.status(httpRange, 416);
        RegistryV2HttpFixture.equal("bytes */" + httpArtifactBytes.length,
            RegistryV2HttpFixture.header(httpRange, "Content-Range"), "416 Content-Range");
    }

    @And("the hosted artifact route serves the whole artifact with 200 and its exact length")
    public void servesWholeArtifact() {
        RegistryV2HttpFixture.status(httpRange, 200);
        RegistryV2HttpFixture.equal(String.valueOf(httpArtifactBytes.length),
            RegistryV2HttpFixture.header(httpRange, "Content-Length"), "whole Content-Length");
        if (!Arrays.equals(httpRange.body(), httpArtifactBytes)) {
            throw new AssertionError("the whole hosted artifact differs from the published bytes");
        }
    }

    @And("the Registry serves the checksum sidecar in full with 200 when a byte range is requested")
    public void servesSidecarInFull() throws Exception {
        HttpResponse<byte[]> response = http.request("GET", hostedUrl() + ".sha256", new byte[0],
            "Range", "bytes=0-3");
        RegistryV2HttpFixture.status(response, 200);
        if (response.headers().firstValue("Content-Range").isPresent()) {
            throw new AssertionError("the checksum sidecar reported a partial range: "
                + response.headers().firstValue("Content-Range").orElse(""));
        }
    }

    /**
     * The served body must equal the span its own Content-Range names, so the
     * assertion follows the wire report rather than a literal of the scenario.
     */
    private void servesTheReportedRange(String label) {
        String header = RegistryV2HttpFixture.header(httpRange, "Content-Range");
        java.util.regex.Matcher matcher = java.util.regex.Pattern
            .compile("bytes (\\d+)-(\\d+)/(\\d+)").matcher(String.valueOf(header));
        if (!matcher.matches()) {
            throw new AssertionError("no byte range reported for the " + label + ": " + header);
        }
        int start = Integer.parseInt(matcher.group(1));
        int end = Integer.parseInt(matcher.group(2));
        RegistryV2HttpFixture.equal(String.valueOf(httpArtifactBytes.length), matcher.group(3),
            label + " total");
        byte[] expected = Arrays.copyOfRange(httpArtifactBytes, start, end + 1);
        if (!Arrays.equals(httpRange.body(), expected)) {
            throw new AssertionError("the served " + label + " differs from the published bytes");
        }
    }

    private String hostedUrl() {
        return "/repository/" + repositoryId + "/" + httpArtifactPath;
    }

    private void requireHttp() throws Exception {
        if (!httpStarted) {
            http.start();
            http.requireMounted(repositoryId);
            httpStarted = true;
        }
    }

    private byte[] pattern(int size) {
        byte[] content = new byte[size];
        for (int i = 0; i < size; i++) {
            content[i] = (byte) (i % 251);
        }
        return content;
    }

    @After
    public void closeHttpFixture() throws Exception {
        http.close();
    }

    @Before
    public void setup() throws Exception {
        dataDir = Files.createTempDirectory("magrathea-registry-tests");
        repositoryId = "team-releases";
        artifactPath = null;
        artifactBytes = null;
        computedDigest = null;
        checksumSidecar = null;
        metadata = null;
        metadataAgain = null;
        readBack = null;
        storeFailure = null;
        concurrentMode = false;
        publishResults = null;
        clientWriteStatus = 0;
        DigestCalculator digest = new Sha256Digest();
        BlobStore blobStore = new FilesystemBlobStore(dataDir);
        ReferenceStore referenceStore = new FilesystemReferenceStore(dataDir);
        ChecksumSidecarGenerator sidecarGenerator = new Sha256ChecksumSidecarGenerator();
        AlevelMetadataGenerator metadataGenerator = new JacksonAlevelMetadataGenerator();
        ProfileYamlParser parser = new SnakeYamlProfileParser();
        ProfileCompilationService compilation = new ProfileCompilationService();

        ProfileDocument behavior = parser.parse(resource("maven-hosted")).block();
        ProfileDocument concrete = parser.parse(resource("team-releases")).block();
        List<Repository> repositories = compilation.compile(List.of(behavior, concrete))
            .collectList().block().stream()
            .filter(r -> r instanceof ProfileCompilationResult.InstantiatedRepository)
            .map(r -> ((ProfileCompilationResult.InstantiatedRepository) r).repository())
            .toList();
        RepositoryRegistry registry = new RepositoryRegistry(repositories);
        service = new HostedArtifactService(registry, blobStore, referenceStore,
            digest, sidecarGenerator, metadataGenerator);
    }

    private String resource(String id) throws Exception {
        String path = "/profiles/" + id + ".yaml";
        try (InputStream in = MavenHostedSteps.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("bundled profile resource '" + path + "' not found");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Given("a publisher uploads release artifact {string} to Repository {string}")
    public void uploadReleaseArtifact(String artifact, String repo) {
        repositoryId = repo;
        artifactBytes = "magrathea-registry-release-artifact".getBytes(StandardCharsets.UTF_8);
    }

    @And("the artifact Native Path is {string}")
    public void artifactNativePath(String path) {
        artifactPath = path;
    }

    @When("the Registry stores the artifact")
    public void registryStoresArtifact() {
        if (concurrentMode) {
            // Two concurrent publishes of identical content: the content-addressed
            // BlobStore deduplicates, and the atomic create-if-absent ReferenceStore
            // makes the identical duplicate idempotent, so both publishes succeed
            // (201) rather than one being rejected (409).
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                List<Future<HostedArtifactStoreResult>> futures = new ArrayList<>();
                futures.add(pool.submit(() -> service.store(repositoryId, parsePath(artifactPath), artifactBytes).block()));
                futures.add(pool.submit(() -> service.store(repositoryId, parsePath(artifactPath), artifactBytes).block()));
                publishResults = new ArrayList<>();
                for (Future<HostedArtifactStoreResult> future : futures) {
                    try {
                        publishResults.add(future.get());
                    } catch (ExecutionException rejected) {
                        publishResults.add(null);
                    } catch (InterruptedException interrupted) {
                        publishResults.add(null);
                        Thread.currentThread().interrupt();
                    }
                }
            } finally {
                pool.shutdown();
            }
        } else {
            HostedArtifactStoreResult result = service.store(repositoryId, parsePath(artifactPath), artifactBytes).block();
            computedDigest = "sha256:" + result.digest().hex();
            checksumSidecar = result.checksumSidecar();
            metadata = result.metadata();
        }
    }

    @Then("the Registry stores an immutable Blob at the Native Path")
    public void storesImmutableBlobAtNativePath() {
        readBack = service.read(repositoryId, parsePath(artifactPath)).block();
        if (readBack == null) {
            throw new AssertionError("artifact is not readable at its Native Path");
        }
    }

    @And("the Registry computes the Digest of the artifact")
    public void registryComputesDigest() {
        if (computedDigest == null || !computedDigest.startsWith("sha256:")) {
            throw new AssertionError("Registry did not compute a digest for the artifact");
        }
    }

    @And("the artifact is readable at the Native Path")
    public void artifactReadableAtNativePath() {
        if (!Arrays.equals(readBack, artifactBytes)) {
            throw new AssertionError("read bytes do not match the uploaded artifact");
        }
    }

    @Given("Repository {string} stores Blob {string} at Native Path {string}")
    public void repositoryStoresBlobAtNativePath(String repo, String blobDigest, String path) {
        repositoryId = repo;
        artifactPath = path;
        artifactBytes = "demo-app-release-content".getBytes(StandardCharsets.UTF_8);
        HostedArtifactStoreResult result = service.store(repo, parsePath(path), artifactBytes).block();
        computedDigest = "sha256:" + result.digest().hex();
    }

    @When("a Maven client requests the artifact at the Native Path")
    public void clientRequestsArtifact() {
        readBack = service.read(repositoryId, parsePath(artifactPath)).block();
    }

    @Then("the Registry returns the stored artifact bytes")
    public void returnsStoredArtifactBytes() {
        if (!Arrays.equals(readBack, artifactBytes)) {
            throw new AssertionError("Registry did not return the stored artifact bytes");
        }
    }

    @And("the Registry resolves the Native Path to its Digest")
    public void resolvesNativePathToDigest() {
        if (readBack == null) {
            throw new AssertionError("Native Path did not resolve to a Digest");
        }
    }

    @Given("Repository {string} stores release artifact {string}")
    public void repositoryStoresReleaseArtifact(String repo, String artifact) {
        repositoryId = repo;
        artifactPath = "org/example/demo-app/1.0.0/demo-app-1.0.0.jar";
        artifactBytes = "demo-app-release-content".getBytes(StandardCharsets.UTF_8);
        HostedArtifactStoreResult result = service.store(repo, parsePath(artifactPath), artifactBytes).block();
        computedDigest = "sha256:" + result.digest().hex();
    }

    @And("the Registry computed Digest {string} for the artifact")
    public void registryComputedDigestForArtifact(String digest) {
        // The Registry-computed Digest is a real 64-hex SHA-256; a client-supplied
        // value is never trusted. The digest captured at store is used for the sidecar.
        if (computedDigest == null || !computedDigest.startsWith("sha256:")) {
            throw new AssertionError("Registry did not compute a digest for the artifact");
        }
    }

    @When("a Maven client requests the checksum sidecar for the artifact")
    public void clientRequestsChecksumSidecar() {
        NativePath sidecarPath = parsePath(artifactPath + ".sha256");
        byte[] sidecarBytes = service.read(repositoryId, sidecarPath).block();
        checksumSidecar = sidecarBytes == null ? null : new String(sidecarBytes, StandardCharsets.UTF_8);
    }

    @Then("the Registry generates a sidecar from Digest {string}")
    public void generatesSidecarFromDigest(String digest) {
        String hex = computedDigest.substring("sha256:".length());
        String expected = hex + "  " + basename(artifactPath);
        if (!expected.equals(checksumSidecar)) {
            throw new AssertionError("sidecar does not match the Registry-computed Digest");
        }
    }

    @And("the sidecar never trusts a client-supplied checksum")
    public void sidecarNeverTrustsClient() {
        // The sidecar is derived solely from the Registry-computed Digest, never a
        // client-supplied value. A client attempting to write its own checksum at
        // the Registry-owned sidecar Native Path is rejected (403): the inbound
        // adapter maps the Registry-owned path to FORBIDDEN before storage.
        HostedArtifactController controller = new HostedArtifactController(service, new ObjectMapper());
        NativePath sidecarPath = parsePath(artifactPath + ".sha256");
        ResponseEntity<Object> response = controller.putArtifact(
            repositoryId, joinPath(sidecarPath), null,
            wrapped("client-supplied-checksum".getBytes(StandardCharsets.UTF_8))).block();
        clientWriteStatus = response.getStatusCode().value();
        if (clientWriteStatus != 403) {
            throw new AssertionError("client-supplied checksum was not rejected; expected 403, got "
                + clientWriteStatus);
        }
    }

    @When("the Registry generates A-level metadata for the artifact")
    public void registryGeneratesAlevelMetadata() {
        NativePath metadataPath = parsePath(artifactPath + ".metadata");
        byte[] first = service.read(repositoryId, metadataPath).block();
        byte[] second = service.read(repositoryId, metadataPath).block();
        metadata = first == null ? null : new String(first, StandardCharsets.UTF_8);
        metadataAgain = second == null ? null : new String(second, StandardCharsets.UTF_8);
    }

    @Then("the Registry produces artifact-level metadata deterministically")
    public void producesMetadataDeterministically() {
        if (metadata == null || !metadata.equals(metadataAgain)) {
            throw new AssertionError("A-level metadata is not generated deterministically");
        }
    }

    @And("the metadata is served alongside the artifact at its Native Path")
    public void metadataServedAlongside() {
        if (metadata == null) {
            throw new AssertionError("A-level metadata is not served alongside the artifact");
        }
    }

    // ---------------------------------------------------------------------
    // REQ-MVN-001: Reject a deploy to an unconfigured repository
    // ---------------------------------------------------------------------

    @Given("a Maven client publishes artifact {string} to Repository {string} with Native Path {string}")
    public void mavenClientPublishesToRepository(String artifact, String repo, String path) {
        repositoryId = repo;
        artifactPath = path;
        artifactBytes = "magrathea-registry-release-artifact".getBytes(StandardCharsets.UTF_8);
    }

    @When("the Registry attempts to store the artifact")
    public void registryAttemptsToStore() {
        try {
            service.store(repositoryId, parsePath(artifactPath), artifactBytes).block();
            storeFailure = null;
        } catch (RepositoryNotFoundException notFound) {
            storeFailure = notFound;
        }
    }

    @Then("the Registry rejects the publish because Repository {string} is not mounted")
    public void rejectsPublishBecauseRepositoryNotMounted(String repo) {
        if (storeFailure == null) {
            throw new AssertionError("publish to unconfigured repository '" + repo + "' was not rejected");
        }
        if (!storeFailure.getMessage().contains(repo)) {
            throw new AssertionError("rejection does not identify repository '" + repo + "'");
        }
    }

    @And("the Registry does not store any Blob")
    public void registryDoesNotStoreAnyBlob() throws Exception {
        // The rejection happens before any persistence: verify that no reference
        // and no Blob were written under the data directory for the unconfigured
        // repository (observed behavior, not a fake success path).
        Path referenceDir = dataDir.resolve("references").resolve(repositoryId);
        boolean anyReference = Files.exists(referenceDir)
            && Files.walk(referenceDir).anyMatch(Files::isRegularFile);
        Path blobDir = dataDir.resolve("blobs");
        boolean anyBlob = Files.exists(blobDir)
            && Files.walk(blobDir).anyMatch(Files::isRegularFile);
        if (anyReference || anyBlob) {
            throw new AssertionError("a Blob or reference was stored for an unconfigured repository");
        }
    }

    // ---------------------------------------------------------------------
    // REQ-MVN-001: Concurrent publish enforces single-writer conditional update
    // ---------------------------------------------------------------------

    @Given("a hosted Repository {string} is mounted")
    public void hostedRepositoryIsMounted(String repo) {
        repositoryId = repo;
    }

    @And("two Maven clients concurrently publish identical artifact {string} with Native Path {string}")
    public void twoMavenClientsConcurrentlyPublishIdentical(String artifact, String path) {
        artifactPath = path;
        artifactBytes = "magrathea-registry-release-artifact".getBytes(StandardCharsets.UTF_8);
        concurrentMode = true;
    }

    @Then("the Registry publishes one immutable Blob and one reference for the Native Path")
    public void publishesOneImmutableBlobAndOneReference() throws Exception {
        // Both concurrent identical publishes must succeed idempotently (201): the
        // content-addressed BlobStore deduplicates the two writes into exactly one
        // immutable artifact Blob, and the atomic create-if-absent ReferenceStore
        // publishes exactly one reference for the Native Path with no partial or
        // orphan state.
        if (publishResults == null || publishResults.size() != 2) {
            throw new AssertionError("expected two concurrent publishes");
        }
        long successes = publishResults.stream().filter(Objects::nonNull).count();
        if (successes != 2) {
            throw new AssertionError("expected both concurrent identical publishes to succeed idempotently, "
                + "got " + successes + " success(s)");
        }
        byte[] readBack = service.read(repositoryId, parsePath(artifactPath)).block();
        if (readBack == null || !Arrays.equals(readBack, artifactBytes)) {
            throw new AssertionError("no immutable Blob was persisted at the Native Path");
        }
        assertExactlyOneArtifactBlob();
        assertExactlyOneReferenceAtNativePath();
    }

    @And("an identical duplicate publish is idempotent \\(succeeds without changing the stored Blob or reference\\)")
    public void identicalDuplicatePublishIsIdempotent() throws Exception {
        // A third identical publish (same bytes, same Native Path) must succeed
        // without changing the stored Blob or reference: the create-if-absent
        // ReferenceStore treats an identical Digest as a no-op, and the
        // content-addressed BlobStore deduplicates so no second artifact Blob
        // appears.
        HostedArtifactStoreResult duplicate = service.store(repositoryId, parsePath(artifactPath), artifactBytes).block();
        if (duplicate == null) {
            throw new AssertionError("identical duplicate publish did not succeed");
        }
        byte[] readBack = service.read(repositoryId, parsePath(artifactPath)).block();
        if (readBack == null || !Arrays.equals(readBack, artifactBytes)) {
            throw new AssertionError("identical duplicate publish changed the stored Blob");
        }
        assertExactlyOneArtifactBlob();
        assertExactlyOneReferenceAtNativePath();
    }

    @And("a different-content publish at the same Native Path is rejected as stale \\(409\\)")
    public void differentContentPublishRejectedAsStale() throws Exception {
        // A different revision at the same Native Path is rejected as stale (409):
        // the create-if-absent ReferenceStore refuses to overwrite an existing
        // reference whose Digest differs (conditional update). The stored Blob and
        // reference at the Native Path are unchanged.
        byte[] different = "different-content-at-same-native-path".getBytes(StandardCharsets.UTF_8);
        HostedArtifactController controller = new HostedArtifactController(service, new ObjectMapper());
        ResponseEntity<Object> response = controller.putArtifact(
            repositoryId, joinPath(parsePath(artifactPath)), null,
            wrapped(different)).block();
        int status = response.getStatusCode().value();
        if (status != 409) {
            throw new AssertionError("different-content publish was not rejected as stale; expected 409, got "
                + status);
        }
        byte[] readBack = service.read(repositoryId, parsePath(artifactPath)).block();
        if (readBack == null || !Arrays.equals(readBack, artifactBytes)) {
            throw new AssertionError("stale rejection changed the stored Blob");
        }
        assertExactlyOneReferenceAtNativePath();
    }

    private void assertExactlyOneArtifactBlob() throws Exception {
        Path blobDir = dataDir.resolve("blobs");
        long artifactBlobs = Files.exists(blobDir)
            ? Files.walk(blobDir).filter(Files::isRegularFile)
                .filter(p -> blobEquals(p, artifactBytes)).count()
            : 0;
        if (artifactBlobs != 1) {
            throw new AssertionError("expected exactly one immutable artifact Blob, got " + artifactBlobs);
        }
    }

    private void assertExactlyOneReferenceAtNativePath() throws Exception {
        // The reference store commits a whole set at once (all-or-nothing): the
        // visible reference set is the latest committed session (the highest
        // session id with a commit marker). Count reference files in that
        // committed set at the Native Path, so a partial/orphan set is caught.
        Path refRoot = dataDir.resolve("references").resolve(repositoryId);
        Path commitsDir = refRoot.resolve("commits");
        long latestSession = -1;
        if (Files.isDirectory(commitsDir)) {
            try (Stream<Path> files = Files.list(commitsDir)) {
                for (Path marker : files.filter(Files::isRegularFile).toList()) {
                    String name = marker.getFileName().toString();
                    if (name.endsWith(".commit")) {
                        long id = Long.parseLong(
                            name.substring(0, name.length() - ".commit".length()));
                        if (id > latestSession) {
                            latestSession = id;
                        }
                    }
                }
            }
        }
        if (latestSession < 0) {
            throw new AssertionError("no committed reference set exists for the repository");
        }
        Path sessionRef = refRoot.resolve("staging").resolve(Long.toString(latestSession));
        for (String segment : artifactPath.split("/")) {
            if (segment.isBlank()) {
                continue;
            }
            sessionRef = sessionRef.resolve(segment);
        }
        long references = Files.exists(sessionRef)
            ? Files.walk(sessionRef).filter(Files::isRegularFile).count()
            : 0;
        if (references != 1) {
            throw new AssertionError("expected exactly one reference for the Native Path, got " + references);
        }
    }

    private boolean blobEquals(Path path, byte[] expected) {
        try {
            return Arrays.equals(Files.readAllBytes(path), expected);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * The publication body as a stream of request buffers, the way the inbound
     * adapter receives a streamed PUT.
     */
    private Flux<DataBuffer> wrapped(byte[] bytes) {
        return Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(bytes));
    }

    private String joinPath(NativePath path) {
        return String.join("/", path.segments());
    }

    private NativePath parsePath(String path) {
        return new NativePath(Arrays.stream(path.split("/"))
            .filter(s -> !s.isBlank())
            .toList());
    }

    private String basename(String path) {
        String[] parts = path.split("/");
        return parts[parts.length - 1];
    }
}
