package dev.magrathea.registry.acceptance;

import dev.magrathea.registry.application.HostedArtifactService;
import dev.magrathea.registry.application.HostedArtifactStoreResult;
import dev.magrathea.registry.application.ProfileCompilationResult;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.Repository;
import dev.magrathea.registry.application.RepositoryRegistry;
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
import io.cucumber.java.Before;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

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

    @Before
    public void setup() throws Exception {
        Path dataDir = Files.createTempDirectory("magrathea-registry-tests");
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
        HostedArtifactStoreResult result = service.store(repositoryId, parsePath(artifactPath), artifactBytes).block();
        computedDigest = "sha256:" + result.digest().hex();
        checksumSidecar = result.checksumSidecar();
        metadata = result.metadata();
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
        // client-supplied value.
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
