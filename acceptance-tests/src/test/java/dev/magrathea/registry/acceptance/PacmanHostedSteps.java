package dev.magrathea.registry.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import dev.magrathea.registry.repositoryapplication.PacmanDetachedSignature;
import dev.magrathea.registry.repositoryapplication.PacmanPackageSigner;
import dev.magrathea.registry.infrastructure.GpgPacmanPackageSigner;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.time.Duration;
import reactor.core.publisher.Flux;

import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.*;

/**
 * Cucumber glue for {@code features/pacman-hosted.feature} (REQ-PAC-001).
 *
 * <p>Story BDD validation drives the real application composition over real HTTP
 * through the scenario-owned fixture: the bundled concrete profiles are mounted by
 * the real startup composer, the transitional publisher stores the repository database,
 * signature and file listing through the hosted route, and the client reads them through
 * the distribution layout. The package-only scenarios submit digest-pinned real
 * {@code makepkg} fixtures and drive the production route, filesystem staging, archive inspector
 * and default unavailable signing adapter; no test double or in-memory production state
 * replaces them. Every assertion checks observed behavior.</p>
 */
public class PacmanHostedSteps {

    private static final String PACMAN_FIXTURE =
        "pacman/magrathea-pacman-fixture-1.0.0-1-%s.pkg.tar.zst";
    private static final String PACMAN_FIXTURE_X86_64_DIGEST =
        "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857";
    private static final String PACMAN_FIXTURE_ANY_DIGEST =
        "sha256:d12c75dc4a90f646926961e09d2d50f9fcc6cdc4cade60cb53202dd507fcaa64";
    private static final String PACMAN_INVALID_FIXTURE =
        "pacman/magrathea-pacman-invalid-1.0.0-1-x86_64.pkg.tar.zst";
    private static final String PACMAN_INVALID_FIXTURE_DIGEST =
        "sha256:f0d585c2382ee2ce9cd76e2fa250c9d4d730877c298900b01eaf69a575de1f75";
    private static final String PACMAN_CONFLICT_FIXTURE =
        "pacman/magrathea-pacman-conflict-1.0.0-1-x86_64.pkg.tar.zst";
    private static final String PACMAN_CONFLICT_FIXTURE_DIGEST =
        "sha256:12685cccd103dc21f850e84f80fb8b4313c70062172afe8abad4b72ebac8a9e0";

    private final RegistryV2HttpFixture registry = new RegistryV2HttpFixture();
    private boolean started;
    private String repositoryId;
    private String architecture;
    private String database;
    private String signature;
    private String listing;
    private byte[] databaseBytes;
    private byte[] signatureBytes;
    private byte[] listingBytes;
    private HttpResponse<byte[]> databaseRead;
    private String publishedPackage;
    private String publishedPackageSignature;
    private byte[] packageBytes;
    private byte[] packageSignatureBytes;
    private HttpResponse<byte[]> packageRead;
    private HttpResponse<byte[]> rangeRead;
    private byte[] rangeBytes;
    private byte[] streamedBytes;
    private String streamedName;
    private HttpResponse<byte[]> streamedPublish;
    private HttpResponse<byte[]> oversizedPublish;
    private String oversizedName;
    private HttpResponse<byte[]> packageOnlyPublish;
    private String packageOnlyName;
    private String publisherSelectedName;
    private byte[] packageOnlyBytes;
    private RuntimeException migrationStartupFailure;
    private RuntimeException gpgKeyringStartupFailure;
    private Path temporaryGpgHome;
    private Path rotatedGpgHome;
    private String rotatedGpgFingerprint;
    private PacmanDetachedSignature rotatedPackageSignature;
    private String gpgFingerprint;
    private String gpgKeyId;
    private PacmanDetachedSignature generatedPackageSignature;
    private List<HttpResponse<byte[]>> concurrentPackageResponses = List.of();
    private List<byte[]> concurrentPackageBodies = List.of();

    @Given("Repository {string} uses its default server signing policy")
    public void repositoryUsesDefaultServerSigningPolicy(String repository) throws Exception {
        repositoryId = repository;
        requireStarted();
        registry.requireSigningMode(repository, "server");
    }

    @Given("Repository {string} explicitly disables server signing")
    public void repositoryExplicitlyDisablesServerSigning(String repository) throws Exception {
        repositoryId = repository;
        requireStarted();
        registry.requireSigningMode(repository, "disabled");
    }

    @Given("Repository {string} uses an ephemeral GPG signing authority")
    public void repositoryUsesEphemeralGpgSigningAuthority(String repository) throws Exception {
        repositoryId = repository;
        createEphemeralGpgAuthority();
    }

    @When("the configured GPG keyring points inside registry.data-dir")
    public void restartWithGpgKeyringInsideDataDirectory() {
        Path keyring = registry.dataDirectory().resolve("private-keyring");
        registry.withProperty("registry.pacman.signing.gpg.home", keyring.toString());
        registry.withProperty("registry.pacman.signing.gpg.key-id", "PUBLIC-TEST-KEY");
        try {
            registry.restart();
            throw new AssertionError("Registry accepted a GPG keyring inside registry.data-dir");
        } catch (RuntimeException expectedFailure) {
            gpgKeyringStartupFailure = expectedFailure;
        }
    }

    @Then("the Registry refuses to start before accessing a key inside its data directory")
    public void refusesGpgKeyringInsideDataDirectory() {
        if (gpgKeyringStartupFailure == null) {
            throw new AssertionError("Registry did not fail for a GPG keyring inside registry.data-dir");
        }
        boolean externalPathDiagnostic = false;
        for (Throwable cause = gpgKeyringStartupFailure; cause != null; cause = cause.getCause()) {
            externalPathDiagnostic |= cause.getMessage() != null
                && cause.getMessage().contains("GPG keyring must be outside registry.data-dir");
        }
        if (!externalPathDiagnostic) {
            throw new AssertionError("GPG keyring rejection did not identify the custody constraint",
                gpgKeyringStartupFailure);
        }
        if (Files.exists(registry.dataDirectory().resolve("private-keyring"))) {
            throw new AssertionError("Registry created the prohibited in-data GPG keyring");
        }
    }

    @Given("Repository {string} is configured with a missing GPG signing key")
    public void repositoryUsesMissingGpgSigningKey(String repository) throws Exception {
        repositoryId = repository;
        temporaryGpgHome = Files.createTempDirectory("registry-pacman-missing-gpg-");
        Files.setPosixFilePermissions(temporaryGpgHome,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        gpgKeyId = "DEADBEEFDEADBEEF";
        requireStarted();
    }

    @When("the signing authority signs the x86_64 package fixture as independent chunks")
    public void signingAuthoritySignsPacmanFixture() throws Exception {
        requireStarted();
        byte[] content = pacmanFixture("x86_64");
        int first = content.length / 3;
        int second = first * 2;
        Flux<ByteBuffer> chunks = Flux.just(
            ByteBuffer.wrap(Arrays.copyOfRange(content, 0, first)),
            ByteBuffer.wrap(Arrays.copyOfRange(content, first, second)),
            ByteBuffer.wrap(Arrays.copyOfRange(content, second, content.length)));
        generatedPackageSignature = registry.bean(PacmanPackageSigner.class)
            .signPackage(repositoryId, chunks).block(Duration.ofSeconds(30));
        if (generatedPackageSignature == null) {
            throw new AssertionError("GPG signing completed without a detached signature");
        }
    }

    @Then("the detached package signature verifies with the exported public key")
    public void detachedPackageSignatureVerifies() throws Exception {
        verifyDetachedPackageSignature(generatedPackageSignature, temporaryGpgHome, gpgFingerprint);
    }

    @And("the authority rotates and signs the same fixture with a new key generation")
    public void authorityRotatesToNewKeyGeneration() throws Exception {
        rotatedGpgHome = temporaryGpgHome.resolve("rotated-keyring");
        Files.createDirectory(rotatedGpgHome);
        Files.setPosixFilePermissions(rotatedGpgHome,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        rotatedGpgFingerprint = generateGpgKey(rotatedGpgHome);
        byte[] content = pacmanFixture("x86_64");
        int split = content.length / 2;
        Flux<ByteBuffer> chunks = Flux.just(
            ByteBuffer.wrap(Arrays.copyOfRange(content, 0, split)),
            ByteBuffer.wrap(Arrays.copyOfRange(content, split, content.length)));
        PacmanPackageSigner rotatedSigner = new GpgPacmanPackageSigner(
            "gpg", rotatedGpgHome, rotatedGpgFingerprint);
        rotatedPackageSignature = rotatedSigner.signPackage(repositoryId, chunks)
            .block(Duration.ofSeconds(30));
        if (rotatedPackageSignature == null) {
            throw new AssertionError("Rotated GPG authority returned no detached signature");
        }
    }

    @Then("the rotated detached signature verifies with the exported public key")
    public void rotatedSignatureVerifies() throws Exception {
        verifyDetachedPackageSignature(rotatedPackageSignature, rotatedGpgHome,
            rotatedGpgFingerprint);
    }

    @And("the package signing key generation changes")
    public void packageSigningKeyGenerationChanges() {
        if (generatedPackageSignature.keyGeneration().equals(rotatedPackageSignature.keyGeneration())) {
            throw new AssertionError("GPG key rotation retained the previous key generation");
        }
        equal(rotatedGpgFingerprint, rotatedPackageSignature.keyGeneration(),
            "rotated package signing key generation");
    }

    @Then("the Registry rejects the package-only publication with 501 and a typed incomplete-publication error")
    public void publicationFailsClosedAfterSigning() throws Exception {
        status(packageOnlyPublish, 501);
        equal("PUBLICATION_NOT_IMPLEMENTED",
            jsonField(new String(packageOnlyPublish.body(), StandardCharsets.UTF_8), "error"),
            "incomplete publication error code");
    }

    @When("a publisher submits only package {string} through the server-managed publication route")
    public void submitPackageOnlyThroughServerManagedRoute(String file) throws Exception {
        packageOnlyName = file;
        packageOnlyPublish = registry.request("POST",
            "/repository/" + repositoryId + "/packages", pacmanFixture("x86_64"),
            "Content-Type", "application/octet-stream");
    }

    @When("two publishers concurrently submit different package bytes for one Pacman identity")
    public void concurrentlySubmitDifferentPackagesForOneIdentity() throws Exception {
        byte[] pkginfo = bytes("pkgname = magrathea-pacman-race\npkgver = 1.0.0-1\narch = x86_64\n");
        concurrentPackageBodies = List.of(
            syntheticPacman(pkginfo, contentOfMiB(2, 0x1111L)),
            syntheticPacman(pkginfo, contentOfMiB(2, 0x2222L)));
        String route = "/repository/" + repositoryId + "/packages";
        CompletableFuture<HttpResponse<byte[]>> first = registry.requestAsync("POST", route,
            concurrentPackageBodies.get(0), "Content-Type", "application/octet-stream");
        CompletableFuture<HttpResponse<byte[]>> second = registry.requestAsync("POST", route,
            concurrentPackageBodies.get(1), "Content-Type", "application/octet-stream");
        CompletableFuture.allOf(first, second).join();
        concurrentPackageResponses = List.of(first.join(), second.join());
    }

    @Then("one submission reaches the signing-unavailable boundary and one is rejected as an identity conflict")
    public void concurrentSubmissionsHaveOneWinnerAndOneConflict() {
        long unavailable = concurrentPackageResponses.stream()
            .filter(response -> response.statusCode() == 503).count();
        long conflict = concurrentPackageResponses.stream()
            .filter(response -> response.statusCode() == 409).count();
        equal(1L, unavailable, "concurrent submissions reaching signer");
        equal(1L, conflict, "concurrent identity conflicts");
    }

    @And("both concurrent responses identify the same retained release candidate")
    public void bothConcurrentResponsesIdentifySameCandidate() throws Exception {
        HttpResponse<byte[]> unavailable = concurrentPackageResponses.stream()
            .filter(response -> response.statusCode() == 503).findFirst().orElseThrow();
        HttpResponse<byte[]> conflict = concurrentPackageResponses.stream()
            .filter(response -> response.statusCode() == 409).findFirst().orElseThrow();
        String winnerCandidate = jsonField(new String(unavailable.body(), StandardCharsets.UTF_8),
            "releaseCandidateId");
        String conflictCandidate = jsonField(new String(conflict.body(), StandardCharsets.UTF_8),
            "releaseCandidateId");
        equal(winnerCandidate, conflictCandidate, "candidate reported by concurrent responses");
        int conflictIndex = concurrentPackageResponses.indexOf(conflict);
        equal(digest(concurrentPackageBodies.get(conflictIndex)),
            jsonField(new String(conflict.body(), StandardCharsets.UTF_8), "packageDigest"),
            "rejected concurrent package digest");
    }

    @And("the concurrently rejected package bytes are not retained as a Blob")
    public void concurrentlyRejectedPackageIsNotRetainedAsBlob() throws Exception {
        HttpResponse<byte[]> conflict = concurrentPackageResponses.stream()
            .filter(response -> response.statusCode() == 409).findFirst().orElseThrow();
        String rejectedDigest = jsonField(new String(conflict.body(), StandardCharsets.UTF_8),
            "packageDigest").substring("sha256:".length());
        Path rejectedBlob = registry.dataDirectory().resolve("blobs").resolve(rejectedDigest);
        if (Files.exists(rejectedBlob)) {
            throw new AssertionError("Conflicting concurrent package Blob was retained: " + rejectedBlob);
        }
        String winnerCandidate = jsonField(new String(conflict.body(), StandardCharsets.UTF_8),
            "releaseCandidateId").substring("sha256:".length());
        if (!Files.isRegularFile(registry.dataDirectory().resolve("blobs").resolve(winnerCandidate))) {
            throw new AssertionError("Winning package Blob is absent: " + winnerCandidate);
        }
    }

    @And("the retained candidate identity index is rewritten in the legacy unscoped format")
    public void rewriteCandidateIdentityIndexToLegacyFormat() throws Exception {
        Path identityDirectory = registry.dataDirectory().resolve("release-candidates").resolve("identity");
        Path scopedIndex;
        try (var files = Files.list(identityDirectory)) {
            scopedIndex = files.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".json"))
                .findFirst().orElseThrow();
        }
        String document = Files.readString(scopedIndex);
        String scopedKey = jsonField(document, "identityKey");
        String legacyKey = legacyPacmanIdentityKey();
        String legacyDocument = document
            .replace("\"repositoryId\":\"" + repositoryId + "\",", "")
            .replace("\"identityKey\":\"" + scopedKey + "\"",
                "\"identityKey\":\"" + legacyKey + "\"");
        Path legacyIndex = identityDirectory.resolve(legacyKey + ".json");
        Files.delete(scopedIndex);
        Files.writeString(legacyIndex, legacyDocument);
    }

    @When("the Registry restarts without the legacy Repository migration mapping")
    public void restartWithoutLegacyRepositoryMapping() {
        registry.withoutProperty("registry.pacman.legacy-candidate-repository-id");
        try {
            registry.restart();
            throw new AssertionError("Registry accepted legacy Pacman candidate indexes without a scope mapping");
        } catch (RuntimeException expectedFailure) {
            migrationStartupFailure = expectedFailure;
        }
    }

    @Then("the Registry refuses startup and preserves the unscoped candidate index")
    public void refusesStartupAndPreservesLegacyCandidateIndex() throws Exception {
        if (migrationStartupFailure == null) {
            throw new AssertionError("No failed Registry startup was recorded for the legacy index");
        }
        boolean migrationDiagnostic = false;
        for (Throwable cause = migrationStartupFailure; cause != null; cause = cause.getCause()) {
            migrationDiagnostic |= cause.getMessage() != null
                && cause.getMessage().contains("registry.pacman.legacy-candidate-repository-id");
        }
        if (!migrationDiagnostic) {
            throw new AssertionError("Startup failure did not identify the required legacy Repository mapping",
                migrationStartupFailure);
        }
        Path legacyIndex = registry.dataDirectory().resolve("release-candidates").resolve("identity")
            .resolve(legacyPacmanIdentityKey() + ".json");
        if (!Files.isRegularFile(legacyIndex)) {
            throw new AssertionError("Unmapped legacy Pacman identity index was not preserved: " + legacyIndex);
        }
    }

    @And("the legacy Pacman identity index is migrated for Repository {string}")
    public void legacyPacmanIdentityIndexMigrated(String repository) throws Exception {
        Path identityDirectory = registry.dataDirectory().resolve("release-candidates").resolve("identity");
        Path legacyIndex = identityDirectory.resolve(legacyPacmanIdentityKey() + ".json");
        if (Files.exists(legacyIndex)) {
            throw new AssertionError("Legacy Pacman identity index still exists: " + legacyIndex);
        }
        String scopedKey = digest(bytes(repository.length() + ":" + repository + "\n"
            + "magrathea-pacman-fixture\n1.0.0-1\nx86_64\n"))
            .substring("sha256:".length());
        Path scopedIndex = identityDirectory.resolve(scopedKey + ".json");
        if (!Files.isRegularFile(scopedIndex)) {
            throw new AssertionError("Repository-scoped Pacman identity index is absent: " + scopedIndex);
        }
        equal(repository, jsonField(Files.readString(scopedIndex), "repositoryId"),
            "migrated Pacman identity repository id");
    }

    @And("exactly one release candidate document is retained")
    public void exactlyOneReleaseCandidateDocumentIsRetained() throws Exception {
        Path candidates = registry.dataDirectory().resolve("release-candidates");
        try (var files = Files.list(candidates)) {
            equal(1L, files.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".json")).count(),
                "retained release candidate documents");
        }
    }

    @When("a publisher submits the real Pacman fixture for architecture {string} with HTTP filename {string}")
    public void submitRealPacmanFixtureForArchitecture(String arch, String file) throws Exception {
        architecture = arch;
        packageOnlyName = pacmanFixtureName(arch);
        publisherSelectedName = file;
        packageOnlyPublish = registry.request("POST",
            "/repository/" + repositoryId + "/packages", pacmanFixture(arch),
            "Content-Type", "application/octet-stream",
            "Content-Disposition", "attachment; filename=\"" + file + "\"");
    }

    @When("a publisher submits corrupt Zstd Pacman content with HTTP filename {string}")
    public void submitCorruptZstdPacmanContent(String file) throws Exception {
        submitPackageOnlyBytes(corruptZstdPacmanContent(), file,
            "magrathea-pacman-corrupt-1.0.0-1-x86_64.pkg.tar.zst");
    }

    @When("a publisher submits truncated Pacman content with HTTP filename {string}")
    public void submitTruncatedPacmanContent(String file) throws Exception {
        submitPackageOnlyBytes(truncatedPacmanContent(), file,
            "magrathea-pacman-truncated-1.0.0-1-x86_64.pkg.tar.zst");
    }

    @When("a publisher submits oversized .PKGINFO Pacman content with HTTP filename {string}")
    public void submitOversizedPkginfoPacmanContent(String file) throws Exception {
        byte[] pkginfo = new byte[1048577];
        Arrays.fill(pkginfo, (byte) '#');
        submitPackageOnlyBytes(syntheticPacman(pkginfo), file,
            "magrathea-pacman-oversized-pkginfo-1.0.0-1-x86_64.pkg.tar.zst");
    }

    @When("a publisher submits unsafe .PKGINFO identity content with HTTP filename {string}")
    public void submitUnsafePkginfoIdentityPacmanContent(String file) throws Exception {
        String document = "pkgname = ../unsafe\npkgver = 1.0.0-1\narch = x86_64\n";
        submitPackageOnlyBytes(syntheticPacman(document.getBytes(StandardCharsets.UTF_8)), file,
            "magrathea-pacman-unsafe-identity-1.0.0-1-x86_64.pkg.tar.zst");
    }

    @When("a publisher submits the malformed Pacman fixture with HTTP filename {string}")
    public void submitMalformedPacmanFixtureWithHttpFilename(String file) throws Exception {
        publisherSelectedName = file;
        packageOnlyName = "magrathea-pacman-invalid-1.0.0-1-x86_64.pkg.tar.zst";
        packageOnlyPublish = registry.request("POST",
            "/repository/" + repositoryId + "/packages", malformedPacmanFixture(),
            "Content-Type", "application/octet-stream",
            "Content-Disposition", "attachment; filename=\"" + file + "\"");
    }

    @When("a publisher submits the conflicting Pacman fixture for architecture {string} with HTTP filename {string}")
    public void submitConflictingPacmanFixtureForArchitecture(String arch, String file) throws Exception {
        architecture = arch;
        packageOnlyName = pacmanFixtureName(arch);
        publisherSelectedName = file;
        packageOnlyPublish = registry.request("POST",
            "/repository/" + repositoryId + "/packages", conflictingPacmanFixture(),
            "Content-Type", "application/octet-stream",
            "Content-Disposition", "attachment; filename=\"" + file + "\"");
    }

    @Then("the Registry rejects the package-only publication with 503 and a typed signing-unavailable error")
    public void rejectsPackageOnlyPublicationWhenSignerUnavailable() {
        status(packageOnlyPublish, 503);
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal("SIGNING_UNAVAILABLE", jsonField(body, "error"),
            "package-only publication error code");
    }

    @And("the signing failure response does not expose GPG key identifiers")
    public void signingFailureResponseDoesNotExposeGpgKeyIdentifiers() {
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        if (body.contains("DEADBEEFDEADBEEF") || body.contains("PRIVATE KEY")) {
            throw new AssertionError("Signing error exposed key material: " + body);
        }
    }

    @Then("the Registry rejects the malformed package with 422 and a typed package-invalid error")
    public void rejectsMalformedPacmanPackage() {
        status(packageOnlyPublish, 422);
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal("PACKAGE_INVALID", jsonField(body, "error"), "malformed package error code");
    }

    @Then("the Registry rejects the conflicting package with 409 and a typed package-conflict error")
    public void rejectsConflictingPacmanPackage() {
        status(packageOnlyPublish, 409);
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal("PACKAGE_CONFLICT", jsonField(body, "error"), "package identity conflict error code");
    }

    @And("the rejected response identifies package {string} version {string} for architecture {string}")
    public void rejectedResponseIdentifiesPackage(String name, String version, String arch) {
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal(name, jsonField(body, "packageName"), "inspected package name");
        equal(version, jsonField(body, "packageVersion"), "inspected package version");
        equal(arch, jsonField(body, "architecture"), "inspected package architecture");
    }

    @And("the rejected response reports canonical Native Path {string}")
    public void rejectedResponseReportsCanonicalNativePath(String nativePath) {
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal(nativePath, jsonField(body, "nativePath"), "canonical Pacman Native Path");
    }

    @And("the rejected response reports the package digest {string}")
    public void rejectedResponseReportsPackageDigest(String expectedDigest) {
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal(expectedDigest, jsonField(body, "packageDigest"), "Registry-computed package digest");
    }

    @And("the rejected response reports the submitted package digest")
    public void rejectedResponseReportsSubmittedPackageDigest() throws Exception {
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal(digest(packageOnlyBytes), jsonField(body, "packageDigest"),
            "Registry-computed submitted package digest");
    }

    @And("the rejected response reports release candidate {string}")
    public void rejectedResponseReportsReleaseCandidate(String expectedCandidateId) {
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal(expectedCandidateId, jsonField(body, "releaseCandidateId"),
            "persisted Pacman release candidate");
    }

    @And("the rejected response reports the existing release candidate {string}")
    public void rejectedResponseReportsExistingReleaseCandidate(String expectedCandidateId) {
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal(expectedCandidateId, jsonField(body, "releaseCandidateId"),
            "existing Pacman release candidate");
    }

    @And("the rejected response reports the conflicting package digest {string}")
    public void rejectedResponseReportsConflictingPackageDigest(String expectedDigest) {
        String body = new String(packageOnlyPublish.body(), StandardCharsets.UTF_8);
        equal(expectedDigest, jsonField(body, "packageDigest"), "conflicting Pacman package digest");
    }

    @And("the release candidate document is persisted under package digest {string}")
    public void releaseCandidateDocumentIsPersistedUnderPackageDigest(String candidateId) throws Exception {
        String digest = candidateId.substring("sha256:".length());
        Path document = registry.dataDirectory().resolve("release-candidates").resolve(digest + ".json");
        if (!Files.isRegularFile(document)) {
            throw new AssertionError("Release candidate document absent: " + document);
        }
        String content = Files.readString(document);
        equal(candidateId, jsonField(content, "candidateId"), "persisted release candidate id");
    }

    @And("no release candidate document is persisted under package digest {string}")
    public void noReleaseCandidateDocumentIsPersistedUnderPackageDigest(String candidateId) {
        String digest = candidateId.substring("sha256:".length());
        Path document = registry.dataDirectory().resolve("release-candidates").resolve(digest + ".json");
        if (Files.exists(document)) {
            throw new AssertionError("Conflicting release candidate document retained: " + document);
        }
    }

    @When("the Registry restarts")
    public void restartsRegistry() {
        registry.restart();
    }

    @And("neither the publisher-selected nor canonical package path is visible")
    public void neitherPublisherSelectedNorCanonicalPathIsVisible() throws Exception {
        for (String file : new String[] {publisherSelectedName, packageOnlyName}) {
            status(registry.request("GET", distributionUrl(file)), 404);
            status(registry.request("GET", "/repository/" + repositoryId + "/"
                + nativePath(file)), 404);
        }
    }

    @And("the previously published repository database remains unchanged")
    public void previouslyPublishedDatabaseRemainsUnchanged() throws Exception {
        assertUnchanged(fetch(database), databaseBytes,
            "repository database after unavailable signing authority");
    }

    @And("no unsigned package or detached signature from the rejected submission is visible")
    public void noUnsignedPackageOrSignatureIsVisible() throws Exception {
        status(registry.request("GET", distributionUrl(packageOnlyName)), 404);
        status(registry.request("GET", distributionUrl(packageOnlyName + ".sig")), 404);
        status(registry.request("GET", "/repository/" + repositoryId + "/"
            + nativePath(packageOnlyName)), 404);
        status(registry.request("GET", "/repository/" + repositoryId + "/"
            + nativePath(packageOnlyName + ".sig")), 404);
    }

    @And("the rejected package-only publication leaves no staged content")
    public void rejectedPackageOnlyPublicationLeavesNoStagedContent() throws Exception {
        long staged = 0L;
        for (String directory : new String[] {"uploads", "inspections"}) {
            Path staging = registry.dataDirectory().resolve(directory);
            if (Files.isDirectory(staging)) {
                try (var paths = Files.list(staging)) {
                    staged += paths.filter(Files::isRegularFile).count();
                }
            }
        }
        equal(0L, staged, "staged or inspected package files after rejected publication");
    }

    @When("a Pacman client resumes the repository database download for architecture {string} from byte {int}")
    public void clientResumesRepositoryDatabaseDownload(String arch, int from) throws Exception {
        architecture = arch;
        requireStarted();
        rangeRead = registry.request("GET", distributionUrl(database), new byte[0],
            "Range", "bytes=" + from + "-");
    }

    @Then("the Registry serves the byte range from byte {int} with 206 partial content")
    public void servesByteRangeFromByte(int from) {
        status(rangeRead, 206);
        rangeBytes = Arrays.copyOfRange(databaseBytes, from, databaseBytes.length);
    }

    @And("the Registry reports the range as bytes {int}-{int} of the published database")
    public void reportsRange(int start, int end) {
        equal("bytes " + start + "-" + end + "/" + databaseBytes.length,
            header(rangeRead, "Content-Range"), "Content-Range");
    }

    @And("the Registry serves the requested byte range bytes unchanged")
    public void servesRangeBytesUnchanged() {
        assertUnchanged(rangeRead.body(), rangeBytes, "byte range");
    }

    @And("a byte range request from byte {int} to byte {int} serves {int} bytes with 206 partial content")
    public void servesBoundedRange(int start, int end, int length) throws Exception {
        HttpResponse<byte[]> response = registry.request("GET", distributionUrl(database), new byte[0],
            "Range", "bytes=" + start + "-" + end);
        status(response, 206);
        equal("bytes " + start + "-" + end + "/" + databaseBytes.length,
            header(response, "Content-Range"), "bounded Content-Range");
        equal(String.valueOf(length), header(response, "Content-Length"), "bounded Content-Length");
        assertUnchanged(response.body(), Arrays.copyOfRange(databaseBytes, start, end + 1), "bounded byte range");
    }

    @And("a byte range request for the last {int} bytes serves bytes {int}-{int} with 206 partial content")
    public void servesSuffixRange(int suffix, int start, int end) throws Exception {
        HttpResponse<byte[]> response = registry.request("GET", distributionUrl(database), new byte[0],
            "Range", "bytes=-" + suffix);
        status(response, 206);
        equal("bytes " + start + "-" + end + "/" + databaseBytes.length,
            header(response, "Content-Range"), "suffix Content-Range");
        assertUnchanged(response.body(), Arrays.copyOfRange(databaseBytes, start, end + 1), "suffix byte range");
    }

    @And("a byte range that is not satisfiable returns 416 with the total published length")
    public void unsatisfiableRangeReturnsNotSatisfiable() throws Exception {
        HttpResponse<byte[]> response = registry.request("GET", distributionUrl(database), new byte[0],
            "Range", "bytes=" + (databaseBytes.length + 10) + "-");
        status(response, 416);
        equal("bytes */" + databaseBytes.length, header(response, "Content-Range"), "416 Content-Range");
    }

    @And("a byte range that is malformed is ignored and the published bytes are served with 200")
    public void malformedRangeIsIgnored() throws Exception {
        HttpResponse<byte[]> response = registry.request("GET", distributionUrl(database), new byte[0],
            "Range", "bytes=garbage");
        status(response, 200);
        assertUnchanged(response.body(), databaseBytes, "full body after a malformed Range");
    }

    @Given("Repository {string} accepts a streamed publication for architecture {string}")
    public void acceptsStreamedPublication(String repository, String arch) throws Exception {
        repositoryId = repository;
        architecture = arch;
        // The capability under test is a publication that exceeds the in-memory
        // request body limit, so the limit is lowered and the declared upload
        // capacity raised accordingly: the scenario proves the streamed route
        // accepts content the buffered route could not hold.
        registry.withProperty("spring.codec.max-in-memory-size", "1MB");
        registry.withProperty("registry.upload.max-size", "8388608");
        requireStarted();
    }

    @When("a publisher publishes a {int} MiB package {string} for architecture {string} through the hosted artifact route")
    public void publishStreamedPackage(int mib, String file, String arch) throws Exception {
        architecture = arch;
        byte[] content = contentOfMiB(mib);
        streamedPublish = registry.request("PUT",
            "/repository/" + repositoryId + "/" + nativePath(file), content,
            "Content-Type", "application/octet-stream");
        streamedBytes = content;
        streamedName = file;
        // The reuse step asserts a fresh read of the streamed publication.
        packageBytes = content;
        publishedPackage = file;
        packageRead = registry.request("GET", distributionUrl(file));
    }

    @When("a publisher attempts a {int} MiB package {string} for architecture {string} through the hosted artifact route")
    public void attemptOversizedPackage(int mib, String file, String arch) throws Exception {
        architecture = arch;
        oversizedName = file;
        oversizedPublish = registry.request("PUT",
            "/repository/" + repositoryId + "/" + nativePath(file), contentOfMiB(mib),
            "Content-Type", "application/octet-stream");
    }

    @Then("the Registry publishes the streamed package with the Registry-computed digest")
    public void publishesStreamedPackageWithComputedDigest() throws Exception {
        status(streamedPublish, 201);
        String reported = jsonField(new String(streamedPublish.body(), StandardCharsets.UTF_8), "digest");
        equal(digest(streamedBytes), reported, "streamed publication digest");
    }

    @And("the Registry rejects the oversized publication with 413 and a typed capacity error")
    public void rejectsOversizedPublication() {
        status(oversizedPublish, 413);
        String body = new String(oversizedPublish.body(), StandardCharsets.UTF_8);
        equal("PAYLOAD_TOO_LARGE", jsonField(body, "error"), "oversized publication error code");
    }

    @And("no publication exists at the oversized package address")
    public void noPublicationAtOversizedAddress() throws Exception {
        status(registry.request("GET", distributionUrl(oversizedName)), 404);
        status(registry.request("GET", "/repository/" + repositoryId + "/" + nativePath(oversizedName)), 404);
    }

    @And("the Registry still serves the published package bytes unchanged")
    public void stillServesPublishedPackageBytesUnchanged() throws Exception {
        assertUnchanged(fetch(streamedName), streamedBytes, "streamed package after a rejected publication");
    }

    private void submitPackageOnlyBytes(byte[] content, String filename,
            String canonicalName) throws Exception {
        packageOnlyBytes = content;
        publisherSelectedName = filename;
        packageOnlyName = canonicalName;
        packageOnlyPublish = registry.request("POST",
            "/repository/" + repositoryId + "/packages", content,
            "Content-Type", "application/octet-stream",
            "Content-Disposition", "attachment; filename=\"" + filename + "\"");
    }

    private byte[] corruptZstdPacmanContent() throws Exception {
        byte[] content = pacmanFixture("x86_64").clone();
        content[content.length / 2] = (byte) (content[content.length / 2] ^ 0x5A);
        return content;
    }

    private byte[] truncatedPacmanContent() throws Exception {
        byte[] content = pacmanFixture("x86_64");
        return Arrays.copyOf(content, content.length / 2);
    }

    private byte[] syntheticPacman(byte[] pkginfo) throws Exception {
        return syntheticPacman(pkginfo, new byte[0]);
    }

    private byte[] syntheticPacman(byte[] pkginfo, byte[] payload) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZstdCompressorOutputStream zstd = new ZstdCompressorOutputStream(output);
                TarArchiveOutputStream tar = new TarArchiveOutputStream(zstd)) {
            TarArchiveEntry metadata = new TarArchiveEntry(".PKGINFO");
            metadata.setSize(pkginfo.length);
            tar.putArchiveEntry(metadata);
            tar.write(pkginfo);
            tar.closeArchiveEntry();
            if (payload.length > 0) {
                TarArchiveEntry packageFile = new TarArchiveEntry("usr/share/magrathea/race-payload");
                packageFile.setSize(payload.length);
                tar.putArchiveEntry(packageFile);
                tar.write(payload);
                tar.closeArchiveEntry();
            }
            tar.finish();
        }
        return output.toByteArray();
    }

    private byte[] pacmanFixture(String arch) throws Exception {
        String resource = pacmanFixtureResource(arch);
        String expectedDigest = pacmanFixtureDigest(arch);
        try (InputStream input = PacmanHostedSteps.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) {
                throw new AssertionError("Pacman fixture resource is absent: " + resource);
            }
            byte[] content = input.readAllBytes();
            equal(expectedDigest, digest(content), "Pacman fixture digest");
            return content;
        }
    }

    private byte[] malformedPacmanFixture() throws Exception {
        try (InputStream input = PacmanHostedSteps.class.getClassLoader()
                .getResourceAsStream(PACMAN_INVALID_FIXTURE)) {
            if (input == null) {
                throw new AssertionError("malformed Pacman fixture resource is absent: "
                    + PACMAN_INVALID_FIXTURE);
            }
            byte[] content = input.readAllBytes();
            equal(PACMAN_INVALID_FIXTURE_DIGEST, digest(content), "malformed Pacman fixture digest");
            return content;
        }
    }

    private byte[] conflictingPacmanFixture() throws Exception {
        try (InputStream input = PacmanHostedSteps.class.getClassLoader()
                .getResourceAsStream(PACMAN_CONFLICT_FIXTURE)) {
            if (input == null) {
                throw new AssertionError("conflicting Pacman fixture resource is absent: "
                    + PACMAN_CONFLICT_FIXTURE);
            }
            byte[] content = input.readAllBytes();
            equal(PACMAN_CONFLICT_FIXTURE_DIGEST, digest(content), "conflicting Pacman fixture digest");
            return content;
        }
    }

    private String legacyPacmanIdentityKey() throws Exception {
        return digest(bytes("magrathea-pacman-fixture\n1.0.0-1\nx86_64\n"))
            .substring("sha256:".length());
    }

    private String pacmanFixtureResource(String arch) {
        return String.format(PACMAN_FIXTURE, arch);
    }

    private String pacmanFixtureName(String arch) {
        return "magrathea-pacman-fixture-1.0.0-1-" + arch + ".pkg.tar.zst";
    }

    private String pacmanFixtureDigest(String arch) {
        return switch (arch) {
            case "x86_64" -> PACMAN_FIXTURE_X86_64_DIGEST;
            case "any" -> PACMAN_FIXTURE_ANY_DIGEST;
            default -> throw new AssertionError("unsupported Pacman fixture architecture: " + arch);
        };
    }

    private byte[] contentOfMiB(int mib) {
        return contentOfMiB(mib, 0x5EED_5EEDL);
    }

    private byte[] contentOfMiB(int mib, long seed) {
        byte[] content = new byte[mib * 1048576];
        new java.util.Random(seed).nextBytes(content);
        return content;
    }

    private String jsonField(String json, String field) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
            .compile("\"" + field + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        if (!matcher.find()) {
            throw new AssertionError("field '" + field + "' is absent from the response: " + json);
        }
        return matcher.group(1);
    }

    @Given("Repository {string} publishes the package {string} for architecture {string}")
    public void publishesPackage(String repository, String file, String arch) throws Exception {
        repositoryId = repository;
        architecture = arch;
        publishedPackage = file;
        packageBytes = arch.equals("any") ? pacmanFixture("any")
            : bytes("magrathea-registry-pacman-package");
        publish(file, packageBytes);
    }

    @And("Repository {string} publishes the package signature {string} for architecture {string}")
    public void publishesPackageSignature(String repository, String file, String arch) throws Exception {
        repositoryId = repository;
        architecture = arch;
        publishedPackageSignature = file;
        packageSignatureBytes = bytes("magrathea-registry-pacman-package-signature");
        publish(file, packageSignatureBytes);
    }

    @When("a Pacman client downloads the package for architecture {string}")
    public void clientDownloadsPackage(String arch) throws Exception {
        architecture = arch;
        requireStarted();
        packageRead = registry.request("GET", distributionUrl(publishedPackage));
    }

    @Then("the Registry serves the published package bytes unchanged")
    public void servesPackageBytesUnchanged() {
        status(packageRead, 200);
        assertUnchanged(packageRead.body(), packageBytes, "package");
    }

    @And("the Registry serves the published package signature bytes unchanged")
    public void servesPackageSignatureBytesUnchanged() throws Exception {
        assertUnchanged(fetch(publishedPackageSignature), packageSignatureBytes, "package signature");
    }

    @And("a request for a package that is not published returns 404")
    public void absentPackageReturnsNotFound() throws Exception {
        status(registry.request("GET", distributionUrl("magrathea-pacman-absent-1.0.0-1-x86_64.pkg.tar.zst")), 404);
    }

    @Given("Repository {string} publishes the repository database {string} for architecture {string}")
    public void publishesRepositoryDatabase(String repository, String file, String arch) throws Exception {
        repositoryId = repository;
        architecture = arch;
        database = file;
        databaseBytes = bytes("magrathea-registry-pacman-database");
        publish(file, databaseBytes);
    }

    @And("Repository {string} publishes the detached signature {string} for architecture {string}")
    public void publishesDetachedSignature(String repository, String file, String arch) throws Exception {
        repositoryId = repository;
        architecture = arch;
        signature = file;
        signatureBytes = bytes("magrathea-registry-pacman-database-signature");
        publish(file, signatureBytes);
    }

    @And("Repository {string} publishes the file listing {string} for architecture {string}")
    public void publishesFileListing(String repository, String file, String arch) throws Exception {
        repositoryId = repository;
        architecture = arch;
        listing = file;
        listingBytes = bytes("magrathea-registry-pacman-file-listing");
        publish(file, listingBytes);
    }

    @When("a Pacman client refreshes the repository database for architecture {string}")
    public void clientRefreshesRepositoryDatabase(String arch) throws Exception {
        architecture = arch;
        databaseRead = registry.request("GET", distributionUrl(database));
    }

    @Then("the Registry serves the published database bytes unchanged")
    public void servesDatabaseBytesUnchanged() {
        status(databaseRead, 200);
        assertUnchanged(databaseRead.body(), databaseBytes, "database");
    }

    @And("the Registry serves the published detached signature bytes unchanged")
    public void servesSignatureBytesUnchanged() throws Exception {
        assertUnchanged(fetch(signature), signatureBytes, "detached signature");
    }

    @And("the Registry serves the published file listing bytes unchanged")
    public void servesFileListingBytesUnchanged() throws Exception {
        assertUnchanged(fetch(listing), listingBytes, "file listing");
    }

    @And("a request for a database that is not published returns 404")
    public void absentDatabaseReturnsNotFound() throws Exception {
        status(registry.request("GET", distributionUrl("pacman-releases-absent.db")), 404);
    }

    @And("a Repository that is not mounted returns 404 instead of a server error")
    public void unmountedRepositoryReturnsNotFound() throws Exception {
        status(registry.request("GET", "/absent-releases/os/x86_64/absent-releases.db"), 404);
    }

    /**
     * Stores the file through the hosted artifact route at the Native Path the
     * distribution layout addresses, so the published bytes are exactly the bytes
     * the client must be served.
     */
    private void publish(String file, byte[] content) throws Exception {
        requireStarted();
        HttpResponse<byte[]> response = registry.request("PUT",
            "/repository/" + repositoryId + "/" + nativePath(file), content,
            "Content-Type", "application/octet-stream");
        status(response, 201);
    }

    private byte[] fetch(String file) throws Exception {
        HttpResponse<byte[]> response = registry.request("GET", distributionUrl(file));
        status(response, 200);
        return response.body();
    }

    private void assertUnchanged(byte[] served, byte[] published, String label) {
        if (!Arrays.equals(served, published)) {
            throw new AssertionError("served " + label + " bytes differ from the published bytes");
        }
    }

    private void createEphemeralGpgAuthority() throws Exception {
        temporaryGpgHome = Files.createTempDirectory("registry-pacman-gpg-");
        Files.setPosixFilePermissions(temporaryGpgHome,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        gpgFingerprint = generateGpgKey(temporaryGpgHome);
        gpgKeyId = gpgFingerprint;
    }

    private String generateGpgKey(Path home) throws Exception {
        runGpg(home, null, "--pinentry-mode", "loopback", "--passphrase", "",
            "--quick-generate-key", "Magrathea Pacman Test <pacman-test@invalid>",
            "ed25519", "sign", "0");
        String keys = new String(runGpg(home, null, "--with-colons", "--fingerprint",
            "--list-secret-keys", "pacman-test@invalid"), StandardCharsets.UTF_8);
        return Arrays.stream(keys.split("\\R"))
            .filter(line -> line.startsWith("fpr:"))
            .map(line -> line.split(":", -1))
            .map(fields -> fields[9])
            .findFirst().orElseThrow(() -> new AssertionError("GPG did not expose a primary key fingerprint"));
    }

    private void verifyDetachedPackageSignature(PacmanDetachedSignature signature,
            Path signingHome, String fingerprint) throws Exception {
        if (signature == null) {
            throw new AssertionError("No detached Pacman package signature was captured");
        }
        equal(fingerprint, signature.keyId(), "GPG signature key id");
        equal(fingerprint, signature.keyGeneration(), "GPG key generation");
        if (signature.content().length == 0) {
            throw new AssertionError("GPG returned an empty detached package signature");
        }
        Path verifyHome = signingHome.resolve("verify-home");
        Files.createDirectories(verifyHome);
        Files.setPosixFilePermissions(verifyHome,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        byte[] publicKey = runGpg(signingHome, null, "--armor", "--export", fingerprint);
        runGpg(verifyHome, publicKey, "--import");
        Path packageFile = signingHome.resolve("fixture.pkg.tar.zst");
        Path signatureFile = signingHome.resolve("fixture.pkg.tar.zst.sig");
        Files.write(packageFile, pacmanFixture("x86_64"));
        Files.write(signatureFile, signature.content());
        runGpg(verifyHome, null, "--verify", signatureFile.toString(), packageFile.toString());
    }

    private void stopGpgAgent(Path home) throws Exception {
        Process process = new ProcessBuilder("gpgconf", "--homedir", home.toString(),
            "--kill", "gpg-agent").redirectErrorStream(true).start();
        if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("GPG agent did not stop within the cleanup bound");
        }
        byte[] output = process.getInputStream().readAllBytes();
        if (process.exitValue() != 0) {
            throw new AssertionError("GPG agent cleanup failed: "
                + new String(output, StandardCharsets.UTF_8));
        }
    }

    private byte[] runGpg(Path home, byte[] input, String... arguments) throws Exception {
        List<String> command = new java.util.ArrayList<>(List.of("gpg", "--batch", "--no-tty",
            "--homedir", home.toString()));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (input != null) {
            process.getOutputStream().write(input);
        }
        process.getOutputStream().close();
        if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("GPG command timed out");
        }
        byte[] output = process.getInputStream().readAllBytes();
        if (process.exitValue() != 0) {
            throw new AssertionError("GPG command failed with exit " + process.exitValue() + ": "
                + new String(output, StandardCharsets.UTF_8));
        }
        return output;
    }

    private void requireStarted() throws Exception {
        if (!started) {
            registry.withProperty("registry.pacman.legacy-candidate-repository-id", "pacman-releases");
            if (temporaryGpgHome != null) {
                registry.withProperty("registry.pacman.signing.gpg.home", temporaryGpgHome.toString());
                registry.withProperty("registry.pacman.signing.gpg.key-id", gpgKeyId);
            }
            registry.start();
            registry.requireMounted(repositoryId);
            started = true;
        }
    }

    private String nativePath(String file) {
        return "os/" + architecture + "/" + file;
    }

    private String distributionUrl(String file) {
        return "/" + repositoryId + "/os/" + architecture + "/" + file;
    }

    @After
    public void cleanup() throws Exception {
        try {
            registry.close();
        } finally {
            if (temporaryGpgHome != null && Files.exists(temporaryGpgHome)) {
                try {
                    Path verifyHome = temporaryGpgHome.resolve("verify-home");
                    if (Files.isDirectory(verifyHome)) {
                        stopGpgAgent(verifyHome);
                    }
                    Path rotatedHome = temporaryGpgHome.resolve("rotated-keyring");
                    Path rotatedVerifyHome = rotatedHome.resolve("verify-home");
                    if (Files.isDirectory(rotatedVerifyHome)) {
                        stopGpgAgent(rotatedVerifyHome);
                    }
                    if (Files.isDirectory(rotatedHome)) {
                        stopGpgAgent(rotatedHome);
                    }
                    stopGpgAgent(temporaryGpgHome);
                } finally {
                    try (var paths = Files.walk(temporaryGpgHome)) {
                        for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                            Files.delete(path);
                        }
                    }
                }
            }
        }
    }
}
