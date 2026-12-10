package dev.magrathea.registry.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.PacmanArchitectureMetadata;
import dev.magrathea.registry.repositoryapplication.PacmanCurrentRelease;
import dev.magrathea.registry.repositoryapplication.PacmanDetachedSignature;
import dev.magrathea.registry.repositoryapplication.PacmanGeneratedMetadata;
import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;
import dev.magrathea.registry.repositoryapplication.PacmanSigningAuthority;
import dev.magrathea.registry.repositoryapplication.PacmanPackageSource;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidate;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateReservation;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateStore;
import dev.magrathea.registry.repositoryapplication.PacmanReleasePackage;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSetStore;
import dev.magrathea.registry.repositoryapplication.PacmanRepositoryMetadataGenerator;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.ReferenceExistsException;
import dev.magrathea.registry.infrastructure.GpgPacmanSigningAuthority;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.FileSystems;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.StandardOpenOption;
import java.nio.file.WatchService;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private PacmanGeneratedMetadata generatedMetadata;
    private Map<String, byte[]> generatedDatabases = Map.of();
    private Map<String, byte[]> generatedFileListings = Map.of();
    private byte[] currentReleaseDatabase;
    private byte[] currentReleaseFileListing;
    private String firstPublishedPackageName;
    private Digest currentReleaseRevision;
    private List<HttpResponse<byte[]>> concurrentReleaseResponses = List.of();
    private List<byte[]> concurrentReleaseBodies = List.of();
    private List<PacmanPackageIdentity> concurrentReleaseIdentities = List.of();
    private boolean cancelledPublicationPublisherObservedCancel;
    private Path repoAddCancellationDirectory;
    private long repoAddCancellationPid = -1L;
    private CompletableFuture<HttpResponse<byte[]>> metadataCancellationRequest;
    private Digest metadataCancellationPriorRevision;
    private byte[] metadataCancellationPriorDatabase;
    private PacmanPackageIdentity metadataCancelledIdentity;
    private Digest metadataCancelledDigest;
    private Path gpgSigningControlDirectory;
    private Path gpgSigningArmedMarker;
    private Path gpgSigningStartedMarker;
    private Path gpgSigningPidFile;
    private Path gpgSigningProcessesFile;
    private Path gpgSigningCountFile;
    private Path gpgSigningCountLock;
    private Path gpgSigningPauseAfterFile;
    private Path gpgSigningGateFile;
    private long gpgSigningPid = -1L;
    private CompletableFuture<HttpResponse<byte[]>> gpgSigningCancellationRequest;
    private Digest gpgSigningPriorRevision;
    private byte[] gpgSigningPriorDatabase;
    private PacmanPackageIdentity gpgSigningCancelledIdentity;
    private Digest gpgSigningCancelledDigest;
    private CompletableFuture<HttpResponse<byte[]>> pointerCancellationRequest;
    private Path pointerCancellationClaim;
    private FileChannel pointerCancellationClaimChannel;
    private FileLock pointerCancellationClaimLock;
    private Path pointerCancellationSessionDir;
    private PacmanPackageIdentity pointerCancelledIdentity;
    private Digest pointerCancelledDigest;
    private Digest pointerCancellationPriorRevision;
    private byte[] pointerCancellationPriorDatabase;
    private Path blobRecoveryTemporaryFile;
    private Digest blobRecoveryPriorRevision;
    private byte[] blobRecoveryPriorDatabase;
    private Digest corruptReleaseSetRevision;
    private Digest corruptReleasePackageDigest;
    private PacmanPackageIdentity corruptReleasePackageIdentity;
    private Path interruptedPointerSession;
    private Path interruptedPointerClaim;
    private Path liveInstanceUpload;
    private Digest interruptedPointerPriorRevision;
    private byte[] interruptedPointerPriorDatabase;
    private RegistryV2HttpFixture.RawHttpResponse underreportedLengthResponse;
    private RegistryV2HttpFixture.RawHttpResponse overreportedLengthResponse;
    private Path metadataBlobCancellationDirectory;
    private CompletableFuture<HttpResponse<byte[]>> metadataBlobCancellationRequest;
    private boolean metadataBlobCancellationAccepted;
    private PacmanPackageIdentity metadataBlobCancelledIdentity;
    private Digest metadataBlobCancelledDigest;
    private String metadataBlobCancelledFilename;
    private Path metadataBlobPartialFile;
    private long metadataBlobPartialSize;
    private PacmanPackageIdentity mismatchedLengthIdentity;
    private Digest mismatchedLengthDigest;
    private Digest mismatchedLengthPrefixDigest;
    private Digest mismatchedLengthTruncatedBodyDigest;
    private String mismatchedLengthFilename;

    @When("the Registry generates Pacman metadata for an architecture-any package in Repository {string}")
    public void registryGeneratesArchitectureAnyMetadata(String repository) throws Exception {
        repositoryId = repository;
        requireStarted();
        byte[] packageBytes = pacmanFixture("any");
        PacmanPackageSource source = new PacmanPackageSource(
            new PacmanPackageIdentity("magrathea-pacman-fixture", "1.0.0-1", "any"),
            new Digest(digest(packageBytes).substring("sha256:".length())),
            packageBytes.length, Flux.just(ByteBuffer.wrap(packageBytes)));
        generatedMetadata = registry.bean(PacmanRepositoryMetadataGenerator.class)
            .generate(repositoryId, repositoryId, List.of("x86_64", "aarch64"), List.of(source))
            .block(Duration.ofMinutes(2));
        if (generatedMetadata == null) {
            throw new AssertionError("Pacman metadata generation completed without output");
        }
        Map<String, byte[]> databases = new HashMap<>();
        Map<String, byte[]> fileListings = new HashMap<>();
        for (PacmanArchitectureMetadata metadata : generatedMetadata.architectures()) {
            byte[] databaseBytes = collectBytes(metadata.database());
            byte[] fileListingBytes = collectBytes(metadata.fileListing());
            equal((long) databaseBytes.length, metadata.databaseSize(), "generated database size");
            equal((long) fileListingBytes.length, metadata.fileListingSize(), "generated file-list size");
            databases.put(metadata.architecture(), databaseBytes);
            fileListings.put(metadata.architecture(), fileListingBytes);
        }
        generatedDatabases = Map.copyOf(databases);
        generatedFileListings = Map.copyOf(fileListings);
    }

    @Then("the generated metadata for client architecture {string} contains the architecture-any package and its file listing")
    public void generatedMetadataContainsArchitectureAnyPackage(String clientArchitecture) throws Exception {
        byte[] database = generatedDatabases.get(clientArchitecture);
        byte[] fileListing = generatedFileListings.get(clientArchitecture);
        if (database == null || fileListing == null) {
            throw new AssertionError("generated metadata is absent for client architecture " + clientArchitecture);
        }
        Map<String, byte[]> databaseEntries = tarGzipEntries(database);
        byte[] descriptor = databaseEntries.get("magrathea-pacman-fixture-1.0.0-1/desc");
        if (descriptor == null) {
            throw new AssertionError("generated database omits the architecture-any package descriptor");
        }
        String descriptorText = new String(descriptor, StandardCharsets.UTF_8);
        if (!descriptorText.contains("%FILENAME%\nmagrathea-pacman-fixture-1.0.0-1-any.pkg.tar.zst\n")
                || !descriptorText.contains("%ARCH%\nany\n")) {
            throw new AssertionError("generated database does not preserve canonical any-package identity: "
                + descriptorText);
        }
        Map<String, byte[]> fileEntries = tarGzipEntries(fileListing);
        byte[] files = fileEntries.get("magrathea-pacman-fixture-1.0.0-1/files");
        if (files == null || !new String(files, StandardCharsets.UTF_8)
                .contains("usr/share/magrathea/registry-probe-marker.txt")) {
            throw new AssertionError("generated file listing omits the package payload path");
        }
    }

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

    @Given("Repository {string} explicitly disables signing and has no repo-add executable")
    public void repositoryHasNoMetadataGenerator(String repository) throws Exception {
        repositoryId = repository;
        registry.withProperty("registry.pacman.repo-add.executable",
            "/definitely-not-installed-repo-add");
        requireStarted();
        registry.requireSigningMode(repository, "disabled");
    }

    @Given("Repository {string} explicitly disables server signing and supports architectures {string}")
    public void repositorySupportsMultiplePacmanArchitectures(String repository, String architectures)
            throws Exception {
        repositoryId = repository;
        registry.withProperty("registry.pacman.supported-architectures", architectures);
        requireStarted();
        registry.requireSigningMode(repository, "disabled");
    }

    @Given("Repository {string} uses an ephemeral GPG signing authority")
    public void repositoryUsesEphemeralGpgSigningAuthority(String repository) throws Exception {
        repositoryId = repository;
        createEphemeralGpgAuthority();
        requireStarted();
    }

    @Given("Repository {string} uses an ephemeral GPG authority with a controllable signing process")
    public void repositoryUsesControllableGpgSigningAuthority(String repository) throws Exception {
        repositoryId = repository;
        temporaryGpgHome = Files.createTempDirectory("registry-pacman-cancellable-gpg-");
        Files.setPosixFilePermissions(temporaryGpgHome,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        gpgFingerprint = generateGpgKey(temporaryGpgHome);
        gpgKeyId = gpgFingerprint;
        gpgSigningControlDirectory = temporaryGpgHome;
        gpgSigningArmedMarker = gpgSigningControlDirectory.resolve("pause-signing.armed");
        gpgSigningStartedMarker = gpgSigningControlDirectory.resolve("signing.started");
        gpgSigningPidFile = gpgSigningControlDirectory.resolve("signing.pid");
        gpgSigningProcessesFile = gpgSigningControlDirectory.resolve("signing.processes");
        gpgSigningCountFile = gpgSigningControlDirectory.resolve("signing.count");
        gpgSigningCountLock = gpgSigningControlDirectory.resolve("signing-count.lock");
        gpgSigningPauseAfterFile = gpgSigningControlDirectory.resolve("signing.pause-after");
        gpgSigningGateFile = gpgSigningControlDirectory.resolve("signing.gate");
        Path executable = gpgSigningControlDirectory.resolve("gpg-pause-wrapper");
        String wrapper = """
            #!/bin/sh
            set -eu
            if [ -e '%s' ]; then
              case " $* " in
                *" --detach-sign "*)
                  while ! mkdir '%s' 2>/dev/null; do :; done
                  count=$(cat '%s' 2>/dev/null || echo 0)
                  count=$((count + 1))
                  printf '%%s\\n' "$count" > '%s'
                  rmdir '%s'
                  printf '%%s\\n' "$$" >> '%s'
                  if [ "$count" -ge "$(cat '%s')" ]; then
                    printf '%%s\\n' "$$" > '%s'
                    touch '%s'
                    while [ ! -e '%s' ]; do :; done
                  fi
                  ;;
              esac
            fi
            exec gpg "$@"
            """.formatted(gpgSigningArmedMarker, gpgSigningCountLock,
                gpgSigningCountFile, gpgSigningCountFile, gpgSigningCountLock,
                gpgSigningProcessesFile, gpgSigningPauseAfterFile, gpgSigningPidFile,
                gpgSigningStartedMarker, gpgSigningGateFile);
        Files.writeString(executable, wrapper);
        Files.setPosixFilePermissions(executable,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        registry.withProperty("registry.pacman.signing.gpg.executable", executable.toString());
        requireStarted();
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
        generatedPackageSignature = registry.bean(PacmanSigningAuthority.class)
            .signDetached(repositoryId, chunks).block(Duration.ofSeconds(30));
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
        PacmanSigningAuthority rotatedSigner = new GpgPacmanSigningAuthority(
            "gpg", rotatedGpgHome, rotatedGpgFingerprint);
        rotatedPackageSignature = rotatedSigner.signDetached(repositoryId, chunks)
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

    @Then("the Registry publishes a complete signed release and serves all generated assets")
    public void publishesCompleteSignedPacmanRelease() throws Exception {
        status(packageOnlyPublish, 201);
        byte[] expectedPackage = pacmanFixture("x86_64");
        byte[] servedPackage = fetch(packageOnlyName);
        assertUnchanged(servedPackage, expectedPackage, "published package");
        verifyPublishedSignature(servedPackage, fetch(packageOnlyName + ".sig"), "package");

        byte[] database = fetch(repositoryId + ".db");
        currentReleaseDatabase = database.clone();
        firstPublishedPackageName = packageOnlyName;
        verifyPublishedSignature(database, fetch(repositoryId + ".db.sig"), "database");
        Map<String, byte[]> databaseEntries = tarGzipEntries(database);
        byte[] descriptor = databaseEntries.get("magrathea-pacman-fixture-1.0.0-1/desc");
        if (descriptor == null || !new String(descriptor, StandardCharsets.UTF_8)
                .contains("magrathea-pacman-fixture-1.0.0-1-x86_64.pkg.tar.zst")) {
            throw new AssertionError("generated repository database omits the published package");
        }

        byte[] fileListing = fetch(repositoryId + ".files");
        currentReleaseFileListing = fileListing.clone();
        verifyPublishedSignature(fileListing, fetch(repositoryId + ".files.sig"), "file-list");
        Map<String, byte[]> listingEntries = tarGzipEntries(fileListing);
        byte[] files = listingEntries.get("magrathea-pacman-fixture-1.0.0-1/files");
        if (files == null || !new String(files, StandardCharsets.UTF_8)
                .contains("usr/share/magrathea/registry-probe-marker.txt")) {
            throw new AssertionError("generated file listing omits the package payload");
        }
        currentReleaseRevision = currentReleaseRevision();
    }

    @Then("the Registry publishes a new complete release and retains the previous generation and its assets for rollback")
    public void publishesNextReleaseAndRetainsPreviousGeneration() throws Exception {
        status(packageOnlyPublish, 201);
        Digest previousRevision = currentReleaseRevision;
        PacmanCurrentRelease current = registry.bean(PacmanReleaseSetStore.class).current(repositoryId)
            .block(Duration.ofSeconds(30)).orElseThrow(() ->
                new AssertionError("new Pacman release is absent"));
        if (current.revision().equals(previousRevision)) {
            throw new AssertionError("new package publication did not advance the release revision");
        }
        equal(Optional.of(previousRevision), current.releaseSet().parentRevision(),
            "new release parent revision");
        PacmanReleaseSetStore releaseSets = registry.bean(PacmanReleaseSetStore.class);
        var previous = releaseSets.readRevision(repositoryId, previousRevision)
            .block(Duration.ofSeconds(30)).orElseThrow(() ->
                new AssertionError("previous immutable release set was not retained"));
        equal(1, previous.packages().size(), "retained previous package count");
        equal(2, current.releaseSet().packages().size(), "current package count after append");
        for (var asset : previous.assets()) {
            Long storedSize = registry.bean(BlobStore.class).size(asset.digest()).block(Duration.ofSeconds(30));
            equal(asset.size(), storedSize, "retained release asset size");
        }
        byte[] oldPackage = fetch(firstPublishedPackageName);
        assertUnchanged(oldPackage, pacmanFixture("x86_64"), "package retained in the current generation");
        byte[] newPackage = fetch(packageOnlyName);
        assertUnchanged(newPackage, packageOnlyBytes, "new release package");
        verifyPublishedSignature(newPackage, fetch(packageOnlyName + ".sig"), "new release package");
        byte[] database = fetch(repositoryId + ".db");
        verifyPublishedSignature(database, fetch(repositoryId + ".db.sig"), "new release database");
        Map<String, byte[]> entries = tarGzipEntries(database);
        if (!entries.containsKey("magrathea-pacman-fixture-1.0.0-1/desc")
                || !entries.containsKey("magrathea-next-1.0.0-1/desc")) {
            throw new AssertionError("new release database omitted an old or new package identity");
        }
    }

    @And("an identical package retry leaves the current release revision unchanged")
    public void identicalPackageRetryDoesNotSwitchRelease() throws Exception {
        Digest before = currentReleaseRevision();
        packageOnlyPublish = registry.request("POST", "/repository/" + repositoryId + "/packages",
            pacmanFixture("x86_64"), "Content-Type", "application/octet-stream");
        status(packageOnlyPublish, 201);
        Digest after = currentReleaseRevision();
        equal(before, after, "idempotent release revision");
    }

    @And("a stale current-release revision cannot replace the visible release")
    public void staleRevisionCannotReplaceCurrentRelease() {
        PacmanReleaseSetStore store = registry.bean(PacmanReleaseSetStore.class);
        PacmanCurrentRelease current = store.current(repositoryId).block(Duration.ofSeconds(30))
            .orElseThrow(() -> new AssertionError("current Pacman release is absent"));
        try {
            store.publishConditional(repositoryId, Optional.empty(), current.releaseSet())
                .block(Duration.ofSeconds(30));
            throw new AssertionError("stale absent revision replaced an existing current release");
        } catch (RuntimeException expectedConflict) {
            if (!causedBy(expectedConflict, ReferenceExistsException.class)) {
                throw expectedConflict;
            }
        }
        equal(current.revision(), currentReleaseRevision(), "current revision after stale CAS");
    }

    @Then("the Registry rejects Pacman metadata generation with a typed 503 error")
    public void rejectsUnavailableMetadataGeneration() {
        status(packageOnlyPublish, 503);
        equal("METADATA_GENERATION_UNAVAILABLE",
            jsonField(new String(packageOnlyPublish.body(), StandardCharsets.UTF_8), "error"),
            "metadata-generation failure code");
    }

    @Then("the Registry rejects the publication because signing-generation change needs an explicit operation")
    public void rejectsImplicitSigningGenerationChange() {
        status(packageOnlyPublish, 409);
        equal("SIGNING_GENERATION_CHANGED",
            jsonField(new String(packageOnlyPublish.body(), StandardCharsets.UTF_8), "error"),
            "signing-generation conflict error");
    }

    @Then("no previously published repository database exists")
    public void noPreviouslyPublishedRepositoryDatabaseExists() throws Exception {
        architecture = "x86_64";
        status(registry.request("GET", distributionUrl(repositoryId + ".db")), 404);
    }

    @When("a publisher attempts a direct Native Path write to {string}")
    public void attemptDirectPacmanNativePathWrite(String filename) throws Exception {
        architecture = "x86_64";
        packageOnlyPublish = registry.request("PUT",
            "/repository/" + repositoryId + "/os/x86_64/" + filename,
            bytes("direct write must not bypass package-only publication"),
            "Content-Type", "application/octet-stream");
    }

    @Then("the Registry rejects direct Pacman publication with 403 and a typed Registry-owned-path error")
    public void rejectsDirectPacmanPublication() {
        status(packageOnlyPublish, 403);
        equal("REGISTRY_OWNED_PATH",
            jsonField(new String(packageOnlyPublish.body(), StandardCharsets.UTF_8), "error"),
            "package-only Repository direct write error");
    }

    @And("the current-release pointer remains inaccessible to hosted artifact reads")
    public void currentReleasePointerIsNotHosted() throws Exception {
        status(registry.request("GET",
            "/repository/" + repositoryId + "/pacman/current-release.json"), 404);
    }

    @Then("the Registry publishes a complete unsigned release and serves generated assets")
    public void publishesCompleteUnsignedRelease() throws Exception {
        status(packageOnlyPublish, 201);
        packageBytes = pacmanFixture(architecture);
        assertUnchanged(fetch(packageOnlyName), packageBytes, "unsigned package");
        architecture = "x86_64";
        database = repositoryId + ".db";
        byte[] databaseContent = fetch(database);
        databaseBytes = databaseContent.clone();
        Map<String, byte[]> databaseEntries = tarGzipEntries(databaseContent);
        byte[] descriptor = databaseEntries.get("magrathea-pacman-fixture-1.0.0-1/desc");
        if (descriptor == null || !new String(descriptor, StandardCharsets.UTF_8)
                .contains(packageOnlyName)) {
            throw new AssertionError("unsigned generated database omits the published package");
        }
        listing = repositoryId + ".files";
        byte[] fileListing = fetch(listing);
        listingBytes = fileListing.clone();
        Map<String, byte[]> listingEntries = tarGzipEntries(fileListing);
        byte[] files = listingEntries.get("magrathea-pacman-fixture-1.0.0-1/files");
        if (files == null || !new String(files, StandardCharsets.UTF_8)
                .contains("usr/share/magrathea/registry-probe-marker.txt")) {
            throw new AssertionError("unsigned generated file listing omits the package payload");
        }
    }

    @And("the any package is available under client architecture {string} and its generated index")
    public void anyPackageAvailableForClientArchitecture(String clientArchitecture) throws Exception {
        architecture = clientArchitecture;
        assertUnchanged(fetch(packageOnlyName), packageBytes, "architecture-any client alias");
        byte[] clientDatabase = fetch(repositoryId + ".db");
        Map<String, byte[]> entries = tarGzipEntries(clientDatabase);
        byte[] descriptor = entries.get("magrathea-pacman-fixture-1.0.0-1/desc");
        if (descriptor == null || !new String(descriptor, StandardCharsets.UTF_8)
                .contains(packageOnlyName)) {
            throw new AssertionError("client-architecture database omits the canonical any package");
        }
    }

    @When("the current unsigned release database is downloaded with a byte range after restart")
    public void downloadCurrentDatabaseRangeAfterRestart() throws Exception {
        registry.restart();
        clientResumesRepositoryDatabaseDownload("x86_64", 10);
    }

    @And("the current release package remains available after restart")
    public void currentReleasePackageRemainsAvailableAfterRestart() throws Exception {
        assertUnchanged(fetch(packageOnlyName), packageBytes, "current package after restart");
    }

    @And("the unsigned release exposes no detached signature assets")
    public void unsignedReleaseHasNoSignatures() throws Exception {
        status(registry.request("GET", distributionUrl(packageOnlyName + ".sig")), 404);
        status(registry.request("GET", distributionUrl(repositoryId + ".db.sig")), 404);
        status(registry.request("GET", distributionUrl(repositoryId + ".files.sig")), 404);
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

    @And("a valid scoped replacement index exists beside the legacy index")
    public void createValidScopedReplacementBesideLegacyIndex() throws Exception {
        Path identityDirectory = registry.dataDirectory().resolve("release-candidates").resolve("identity");
        Path legacyIndex = identityDirectory.resolve(legacyPacmanIdentityKey() + ".json");
        String legacyDocument = Files.readString(legacyIndex);
        Path scopedIndex = scopedPacmanIdentityIndex(identityDirectory, repositoryId);
        String scopedKey = scopedIndex.getFileName().toString().replace(".json", "");
        String scopedDocument = legacyDocument.replace(
            "\"identityKey\":\"" + legacyPacmanIdentityKey() + "\"",
            "\"repositoryId\":\"" + repositoryId + "\",\"identityKey\":\""
                + scopedKey + "\"");
        if (scopedDocument.equals(legacyDocument)) {
            throw new AssertionError("Legacy identity key was not found in its index document");
        }
        Files.writeString(scopedIndex, scopedDocument);
    }

    @And("a corrupt scoped Pacman identity index is created beside the legacy index")
    public void createCorruptScopedPacmanIdentityIndex() throws Exception {
        Path identityDirectory = registry.dataDirectory().resolve("release-candidates").resolve("identity");
        Path scopedIndex = scopedPacmanIdentityIndex(identityDirectory, repositoryId);
        Files.writeString(scopedIndex, "{corrupt-scoped-index");
    }

    @When("the Registry restarts with the corrupt scoped identity index")
    public void restartWithCorruptScopedPacmanIdentityIndex() {
        try {
            registry.restart();
            throw new AssertionError("Registry accepted a corrupt scoped index during legacy migration");
        } catch (RuntimeException expectedFailure) {
            migrationStartupFailure = expectedFailure;
        }
    }

    @Then("the Registry refuses migration and preserves both indexes and the candidate")
    public void refusesCorruptIndexMigrationWithoutDeletingData() throws Exception {
        boolean migrationFailure = false;
        for (Throwable cause = migrationStartupFailure; cause != null; cause = cause.getCause()) {
            migrationFailure |= cause.getMessage() != null
                && cause.getMessage().contains("failed to migrate legacy Pacman candidate identity indexes");
        }
        if (migrationStartupFailure == null || !migrationFailure) {
            throw new AssertionError("Startup did not fail closed on the corrupt scoped identity index",
                migrationStartupFailure);
        }
        Path identityDirectory = registry.dataDirectory().resolve("release-candidates").resolve("identity");
        Path legacyIndex = identityDirectory.resolve(legacyPacmanIdentityKey() + ".json");
        Path scopedIndex = scopedPacmanIdentityIndex(identityDirectory, repositoryId);
        if (!Files.isRegularFile(legacyIndex) || !Files.isRegularFile(scopedIndex)) {
            throw new AssertionError("Migration failure deleted either the legacy or scoped index");
        }
        equal("{corrupt-scoped-index", Files.readString(scopedIndex), "preserved corrupt scoped index");
        Path candidate = registry.dataDirectory().resolve("release-candidates")
            .resolve(PACMAN_FIXTURE_X86_64_DIGEST.substring("sha256:".length()) + ".json");
        if (!Files.isRegularFile(candidate)) {
            throw new AssertionError("Migration failure deleted the retained candidate document");
        }
    }

    @When("the corrupt scoped identity index is removed and the Registry restarts")
    public void removeCorruptScopedIndexAndRestart() throws Exception {
        Path identityDirectory = registry.dataDirectory().resolve("release-candidates").resolve("identity");
        Files.delete(scopedPacmanIdentityIndex(identityDirectory, repositoryId));
        registry.restart();
        registry.requireMounted(repositoryId);
    }

    private Path scopedPacmanIdentityIndex(Path identityDirectory, String repository) throws Exception {
        String canonicalIdentity = repository.length() + ":" + repository + "\n"
            + "magrathea-pacman-fixture\n1.0.0-1\nx86_64\n";
        String key = digest(bytes(canonicalIdentity)).substring("sha256:".length());
        return identityDirectory.resolve(key + ".json");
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

    @When("the Registry restarts without its configured GPG signing authority")
    public void restartWithoutSigningAuthority() {
        registry.withoutProperty("registry.pacman.signing.gpg.home");
        registry.withoutProperty("registry.pacman.signing.gpg.key-id");
        registry.restart();
    }

    @When("the Registry restarts with the rotated signing authority")
    public void restartWithRotatedSigningAuthority() {
        registry.withoutProperty("registry.pacman.signing.gpg.home");
        registry.withoutProperty("registry.pacman.signing.gpg.key-id");
        registry.withProperty("registry.pacman.signing.gpg.home", rotatedGpgHome.toString());
        registry.withProperty("registry.pacman.signing.gpg.key-id", rotatedGpgFingerprint);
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

    @And("the current signed release remains unchanged and the rejected package is not visible")
    public void failedSigningPreservesCurrentRelease() throws Exception {
        equal(currentReleaseRevision, currentReleaseRevision(), "current release revision after restart");
        assertUnchanged(fetch(repositoryId + ".db"), currentReleaseDatabase,
            "current database after failed publication");
        assertUnchanged(fetch(repositoryId + ".files"), currentReleaseFileListing,
            "current file listing after failed publication");
        assertUnchanged(fetch(firstPublishedPackageName), pacmanFixture("x86_64"),
            "previously current package after failed publication");
        status(registry.request("GET", distributionUrl(packageOnlyName)), 404);
        status(registry.request("GET", distributionUrl(packageOnlyName + ".sig")), 404);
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
        Path metadataWork = registry.dataDirectory().resolve("pacman-metadata-work");
        if (Files.isDirectory(metadataWork)) {
            try (var paths = Files.list(metadataWork)) {
                staged += paths.filter(path -> path.getFileName().toString().startsWith("generation-")).count();
            }
        }
        equal(0L, staged, "staged package, inspection or metadata workspaces after publication attempt");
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

    @And("the Registry reports the current-release range against the published database length")
    public void reportsCurrentReleaseRange() {
        equal("bytes 10-" + (databaseBytes.length - 1) + "/" + databaseBytes.length,
            header(rangeRead, "Content-Range"), "current-release Content-Range after restart");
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

    @Given("Pacman Repository {string} enforces an {int} MiB upload capacity")
    public void pacmanRepositoryEnforcesCapacity(String repository, int capacityMebibytes) throws Exception {
        repositoryId = repository;
        registry.withProperty("registry.upload.max-size",
            Long.toString(capacityMebibytes * 1024L * 1024L));
        requireStarted();
        registry.requireSigningMode(repositoryId, "disabled");
    }

    @When("a publisher sends an over-capacity package body with Content-Length 1 and then truncates a body whose declared Content-Length exceeds the capacity")
    public void sendMismatchedContentLengthRequests() throws Exception {
        architecture = "x86_64";
        String packageName = "magrathea-mismatched-content-length";
        String pkginfo = "pkgname = " + packageName + (char) 10 + "pkgver = 1.0.0-1" + (char) 10
            + "arch = x86_64" + (char) 10;
        mismatchedLengthIdentity = new PacmanPackageIdentity(packageName, "1.0.0-1", "x86_64");
        mismatchedLengthFilename = mismatchedLengthIdentity.canonicalFilename();
        byte[] payload = new byte[16 * 1024 * 1024];
        new java.util.Random(0xC0FFEE_1610L).nextBytes(payload);
        byte[] actualPackage = syntheticPacman(pkginfo.getBytes(StandardCharsets.UTF_8), payload);
        if (actualPackage.length <= 8L * 1024L * 1024L) {
            throw new AssertionError("mismatched-length package must exceed the configured capacity");
        }
        mismatchedLengthDigest = new Digest(digest(actualPackage).substring("sha256:".length()));
        byte[] actualPrefix = new byte[] { actualPackage[0] };
        mismatchedLengthPrefixDigest = new Digest(digest(actualPrefix).substring("sha256:".length()));
        byte[] truncatedBody = new byte[] { 0x7f };
        mismatchedLengthTruncatedBodyDigest = new Digest(digest(truncatedBody).substring("sha256:".length()));
        underreportedLengthResponse = registry.requestWithDeclaredContentLength("POST",
            "/repository/" + repositoryId + "/packages", actualPackage, 1L, Duration.ofSeconds(30));
        overreportedLengthResponse = registry.requestWithDeclaredContentLength("POST",
            "/repository/" + repositoryId + "/packages", truncatedBody,
            actualPackage.length, Duration.ofSeconds(30));
    }

    @Then("neither mismatched Content-Length request retains a candidate or changes the current release")
    public void mismatchedContentLengthDoesNotPublish() throws Exception {
        equal(0, underreportedLengthResponse.statusCode(),
            "underreported Content-Length is rejected by closing the malformed HTTP connection");
        equal(413, overreportedLengthResponse.statusCode(),
            "declared over-capacity length with a truncated body");
        Path candidateDirectory = registry.dataDirectory().resolve("release-candidates");
        Path blobDirectory = registry.dataDirectory().resolve("blobs");
        for (Digest digest : List.of(mismatchedLengthDigest, mismatchedLengthPrefixDigest,
                mismatchedLengthTruncatedBodyDigest)) {
            if (Files.exists(candidateDirectory.resolve(digest.hex() + ".json"))
                    || Files.exists(blobDirectory.resolve(digest.hex()))) {
                throw new AssertionError("mismatched Content-Length request retained package bytes");
            }
        }
        awaitNoStagedUploads(Duration.ofSeconds(10));
        if (registry.bean(PacmanReleaseSetStore.class).current(repositoryId)
                .block(Duration.ofSeconds(10)).isPresent()) {
            throw new AssertionError("mismatched Content-Length request changed the current release");
        }
        status(registry.request("GET", distributionUrl(mismatchedLengthFilename)), 404);
    }

    @When("a publisher submits a new package named {string} through the server-managed publication route")
    public void submitNewPacmanPackage(String packageName) throws Exception {
        architecture = "x86_64";
        String pkginfo = "pkgname = " + packageName + (char) 10 + "pkgver = 1.0.0-1" + (char) 10
            + "arch = x86_64" + (char) 10;
        byte[] content = syntheticPacman(pkginfo.getBytes(StandardCharsets.UTF_8),
            bytes("payload for " + packageName));
        packageOnlyName = packageName + "-1.0.0-1-x86_64.pkg.tar.zst";
        packageOnlyBytes = content;
        publisherSelectedName = "untrusted-name.pkg.tar.zst";
        packageOnlyPublish = registry.request("POST", "/repository/" + repositoryId + "/packages",
            content, "Content-Type", "application/octet-stream");
    }

    @When("the Registry restarts with a pausing repo-add executable")
    public void restartWithPausingRepoAdd() throws Exception {
        Files.createDirectories(Path.of("target"));
        repoAddCancellationDirectory = Files.createTempDirectory(Path.of("target"),
            "pacman-repo-add-cancellation-");
        Path executable = repoAddCancellationDirectory.resolve("repo-add-pause");
        Files.writeString(executable, """
            #!/bin/sh
            set -eu
            script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
            printf '%s\\n' "$$" > "$script_dir/repo-add.pid"
            touch "$script_dir/repo-add.started"
            exec sleep 600
            """);
        Files.setPosixFilePermissions(executable,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        metadataCancellationPriorRevision = currentReleaseRevision();
        metadataCancellationPriorDatabase = fetch(repositoryId + ".db");
        registry.withProperty("registry.pacman.repo-add.executable", executable.toString());
        registry.restart();
    }

    @When("a publisher cancels a new package publication after native metadata generation starts")
    public void cancelPackagePublicationDuringMetadataGeneration() throws Exception {
        architecture = "x86_64";
        String packageName = "magrathea-cancel-after-metadata";
        String pkginfo = "pkgname = " + packageName + (char) 10 + "pkgver = 1.0.0-1" + (char) 10
            + "arch = x86_64" + (char) 10;
        packageOnlyBytes = syntheticPacman(pkginfo.getBytes(StandardCharsets.UTF_8),
            bytes("payload for " + packageName));
        metadataCancelledIdentity = new PacmanPackageIdentity(packageName, "1.0.0-1", "x86_64");
        packageOnlyName = metadataCancelledIdentity.canonicalFilename();
        metadataCancelledDigest = new Digest(digest(packageOnlyBytes).substring("sha256:".length()));
        metadataCancellationRequest = registry.requestAsync("POST",
            "/repository/" + repositoryId + "/packages", packageOnlyBytes,
            "Content-Type", "application/octet-stream");

        Path started = repoAddCancellationDirectory.resolve("repo-add.started");
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!Files.isRegularFile(started) && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        if (!Files.isRegularFile(started)) {
            throw new AssertionError("repo-add did not start for the cancellable publication");
        }
        repoAddCancellationPid = Long.parseLong(Files.readString(
            repoAddCancellationDirectory.resolve("repo-add.pid")).trim());
        Path candidate = registry.dataDirectory().resolve("release-candidates")
            .resolve(metadataCancelledDigest.hex() + ".json");
        if (!Files.isRegularFile(candidate)) {
            throw new AssertionError("candidate was not persisted before metadata generation began");
        }
        if (!metadataCancellationRequest.cancel(true)) {
            throw new AssertionError("metadata-generation HTTP request was not cancellable");
        }
    }

    @Then("cancellation terminates repo-add, removes the metadata workspace, retains the candidate, and preserves the current release")
    public void cancellationCleansMetadataGeneration() throws Exception {
        if (metadataCancellationRequest == null) {
            throw new AssertionError("metadata-generation request was not recorded");
        }
        long processDeadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (ProcessHandle.of(repoAddCancellationPid).map(ProcessHandle::isAlive).orElse(false)
                && System.nanoTime() < processDeadline) {
            Thread.sleep(25);
        }
        if (ProcessHandle.of(repoAddCancellationPid).map(ProcessHandle::isAlive).orElse(false)) {
            throw new AssertionError("repo-add remained alive after the publication was cancelled");
        }

        Path workspaceRoot = registry.dataDirectory().resolve("pacman-metadata-work");
        long workspaceDeadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (hasGenerationWorkspace(workspaceRoot) && System.nanoTime() < workspaceDeadline) {
            Thread.sleep(25);
        }
        if (hasGenerationWorkspace(workspaceRoot)) {
            throw new AssertionError("cancelled metadata generation left its workspace behind");
        }
        awaitNoStagedUploads(Duration.ofSeconds(15));
        assertRetainedCandidate(metadataCancelledIdentity, metadataCancelledDigest);
        equal(metadataCancellationPriorRevision, currentReleaseRevision(),
            "current revision after metadata-generation cancellation");
        assertUnchanged(fetch(repositoryId + ".db"), metadataCancellationPriorDatabase,
            "current database after metadata-generation cancellation");
        status(registry.request("GET", distributionUrl(packageOnlyName)), 404);
    }

    @Given("Repository {string} has a current release and a controlled large metadata generator")
    public void prepareCurrentReleaseForMetadataStorageCancellation(String repository) throws Exception {
        repositoryId = repository;
        requireStarted();
        registry.requireSigningMode(repositoryId, "disabled");
        architecture = "x86_64";
        String baselineName = "magrathea-metadata-storage-baseline";
        String baselineInfo = "pkgname = " + baselineName + (char) 10 + "pkgver = 1.0.0-1" + (char) 10
            + "arch = x86_64" + (char) 10;
        byte[] baseline = syntheticPacman(baselineInfo.getBytes(StandardCharsets.UTF_8),
            bytes("baseline for metadata storage cancellation"));
        status(registry.request("POST", "/repository/" + repositoryId + "/packages", baseline,
            "Content-Type", "application/octet-stream"), 201);
        metadataCancellationPriorRevision = currentReleaseRevision();
        metadataCancellationPriorDatabase = fetch(repositoryId + ".db");

        Files.createDirectories(Path.of("target"));
        metadataBlobCancellationDirectory = Files.createTempDirectory(Path.of("target"),
            "pacman-metadata-blob-cancellation-");
        Path executable = metadataBlobCancellationDirectory.resolve("repo-add-large-metadata");
        Files.writeString(executable, """
            #!/bin/sh
            set -eu
            script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
            database=$3
            files=${database%.db.tar.gz}.files.tar.gz
            truncate -s 250M "$database"
            truncate -s 250M "$files"
            touch "$script_dir/repo-add.finished"
            """);
        Files.setPosixFilePermissions(executable,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        registry.withProperty("registry.pacman.repo-add.executable", executable.toString());
        registry.withProperty("registry.pacman.metadata.max-document-bytes", "268435456");
        registry.restart();
    }

    @When("a publisher cancels publication while a generated metadata Blob is being staged")
    public void cancelPublicationDuringMetadataBlobStorage() throws Exception {
        architecture = "x86_64";
        String packageName = "magrathea-cancel-metadata-asset";
        String pkginfo = "pkgname = " + packageName + (char) 10 + "pkgver = 1.0.0-1" + (char) 10
            + "arch = x86_64" + (char) 10;
        byte[] packageContent = syntheticPacman(pkginfo.getBytes(StandardCharsets.UTF_8),
            bytes("package for metadata storage cancellation"));
        metadataBlobCancelledIdentity = new PacmanPackageIdentity(packageName, "1.0.0-1", "x86_64");
        metadataBlobCancelledFilename = metadataBlobCancelledIdentity.canonicalFilename();
        metadataBlobCancelledDigest = new Digest(digest(packageContent).substring("sha256:".length()));
        metadataBlobCancellationRequest = registry.requestAsync("POST",
            "/repository/" + repositoryId + "/packages", packageContent,
            "Content-Type", "application/octet-stream");

        Path generated = metadataBlobCancellationDirectory.resolve("repo-add.finished");
        awaitRegularFile(generated, Duration.ofSeconds(20), metadataBlobCancellationRequest,
            "controlled repo-add did not finish generating metadata");
        metadataBlobPartialFile = awaitBlobTemporaryFile(1024 * 1024L,
            250L * 1024L * 1024L, Duration.ofSeconds(20));
        metadataBlobPartialSize = Files.size(metadataBlobPartialFile);
        if (metadataBlobPartialSize >= 250L * 1024L * 1024L) {
            throw new AssertionError("metadata Blob storage completed before cancellation could be injected");
        }
        metadataBlobCancellationAccepted = metadataBlobCancellationRequest.cancel(true);
        if (!metadataBlobCancellationAccepted) {
            throw new AssertionError("metadata-Blob HTTP request completed before cancellation");
        }
    }

    @Then("cancellation removes partial metadata storage and workspace, retains the candidate, and preserves the current release")
    public void cancellationCleansMetadataBlobStorage() throws Exception {
        if (metadataBlobCancellationRequest == null || !metadataBlobCancellationAccepted) {
            throw new AssertionError("metadata-Blob publication cancellation was not accepted");
        }
        awaitNoBlobTemporaryFiles(Duration.ofSeconds(20));
        awaitNoStagedUploads(Duration.ofSeconds(20));
        Path workspaceRoot = registry.dataDirectory().resolve("pacman-metadata-work");
        long workspaceDeadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (hasGenerationWorkspace(workspaceRoot) && System.nanoTime() < workspaceDeadline) {
            Thread.sleep(10);
        }
        if (hasGenerationWorkspace(workspaceRoot)) {
            throw new AssertionError("metadata-Blob cancellation left its generated workspace behind");
        }
        if (Files.exists(metadataBlobPartialFile) || metadataBlobPartialSize <= 0L) {
            throw new AssertionError("metadata-Blob cancellation did not remove the observed partial file");
        }
        assertRetainedCandidate(metadataBlobCancelledIdentity, metadataBlobCancelledDigest);
        equal(metadataCancellationPriorRevision, currentReleaseRevision(),
            "current revision after metadata-Blob cancellation");
        assertUnchanged(fetch(repositoryId + ".db"), metadataCancellationPriorDatabase,
            "current database after metadata-Blob cancellation");
        status(registry.request("GET", distributionUrl(metadataBlobCancelledFilename)), 404);
    }

    @When("a publisher cancels package publication while the GPG signer is active")
    public void cancelPackagePublicationDuringGpgSigning() throws Exception {
        cancelPackagePublicationAtGpgSigning("magrathea-cancel-during-gpg", 1);
    }

    @When("a publisher cancels package publication while generated metadata signing is active")
    public void cancelPackagePublicationDuringMetadataSigning() throws Exception {
        cancelPackagePublicationAtGpgSigning("magrathea-cancel-during-metadata-sign", 2);
    }

    private void cancelPackagePublicationAtGpgSigning(String packageName, int pauseOnSigningCall)
            throws Exception {
        architecture = "x86_64";
        String pkginfo = "pkgname = " + packageName + (char) 10 + "pkgver = 1.0.0-1" + (char) 10
            + "arch = x86_64" + (char) 10;
        packageOnlyBytes = syntheticPacman(pkginfo.getBytes(StandardCharsets.UTF_8),
            bytes("payload for " + packageName));
        gpgSigningCancelledIdentity = new PacmanPackageIdentity(packageName, "1.0.0-1", "x86_64");
        packageOnlyName = gpgSigningCancelledIdentity.canonicalFilename();
        gpgSigningCancelledDigest = new Digest(digest(packageOnlyBytes).substring("sha256:".length()));
        gpgSigningPriorRevision = currentReleaseRevision();
        gpgSigningPriorDatabase = fetch(repositoryId + ".db");
        Files.writeString(gpgSigningCountFile, "0");
        Files.writeString(gpgSigningPauseAfterFile, Integer.toString(pauseOnSigningCall));
        Files.createFile(gpgSigningArmedMarker);
        gpgSigningCancellationRequest = registry.requestAsync("POST",
            "/repository/" + repositoryId + "/packages", packageOnlyBytes,
            "Content-Type", "application/octet-stream");

        long startDeadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!Files.isRegularFile(gpgSigningStartedMarker) && System.nanoTime() < startDeadline) {
            Thread.sleep(25);
        }
        if (!Files.isRegularFile(gpgSigningStartedMarker)) {
            throw new AssertionError("GPG signer did not reach the configured cancellation point");
        }
        gpgSigningPid = Long.parseLong(Files.readString(gpgSigningPidFile).trim());
        if (pauseOnSigningCall > 1 && !hasGenerationWorkspace(
                registry.dataDirectory().resolve("pacman-metadata-work"))) {
            throw new AssertionError("GPG metadata signer started without a retained generation workspace");
        }
        assertRetainedCandidate(gpgSigningCancelledIdentity, gpgSigningCancelledDigest);
        if (!gpgSigningCancellationRequest.cancel(true)) {
            throw new AssertionError("GPG-signing HTTP request was not cancellable");
        }
    }

    @Then("cancellation terminates the GPG signer, retains the candidate, and preserves the current release")
    public void cancellationCleansGpgSigning() throws Exception {
        if (gpgSigningCancellationRequest == null || gpgSigningPid <= 0L) {
            throw new AssertionError("GPG-signing cancellation was not started");
        }
        long processDeadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (ProcessHandle.of(gpgSigningPid).map(ProcessHandle::isAlive).orElse(false)
                && System.nanoTime() < processDeadline) {
            Thread.sleep(25);
        }
        if (ProcessHandle.of(gpgSigningPid).map(ProcessHandle::isAlive).orElse(false)) {
            throw new AssertionError("GPG signer remained alive after publication cancellation");
        }
        for (String processId : Files.readAllLines(gpgSigningProcessesFile)) {
            long id = Long.parseLong(processId);
            long processCleanupDeadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (ProcessHandle.of(id).map(ProcessHandle::isAlive).orElse(false)
                    && System.nanoTime() < processCleanupDeadline) {
                Thread.sleep(25);
            }
            if (ProcessHandle.of(id).map(ProcessHandle::isAlive).orElse(false)) {
                throw new AssertionError("GPG signing child remained alive after request cancellation: " + id);
            }
        }
        assertRetainedCandidate(gpgSigningCancelledIdentity, gpgSigningCancelledDigest);
        equal(gpgSigningPriorRevision, currentReleaseRevision(),
            "current release after GPG-signing cancellation");
        assertUnchanged(fetch(repositoryId + ".db"), gpgSigningPriorDatabase,
            "current database after GPG-signing cancellation");
        failedSigningPreservesCurrentRelease();
        rejectedPackageOnlyPublicationLeavesNoStagedContent();
    }

    @When("a publisher cancels a new release while the current-pointer switch is waiting for its commit claim")
    public void cancelPublicationDuringPointerSwitch() throws Exception {
        architecture = "x86_64";
        String packageName = "magrathea-cancel-pointer-switch";
        String pkginfo = "pkgname = " + packageName + (char) 10 + "pkgver = 1.0.0-1" + (char) 10
            + "arch = x86_64" + (char) 10;
        packageOnlyBytes = syntheticPacman(pkginfo.getBytes(StandardCharsets.UTF_8),
            bytes("payload for " + packageName));
        pointerCancelledIdentity = new PacmanPackageIdentity(packageName, "1.0.0-1", "x86_64");
        pointerCancelledDigest = new Digest(digest(packageOnlyBytes).substring("sha256:".length()));
        packageOnlyName = pointerCancelledIdentity.canonicalFilename();
        pointerCancellationPriorRevision = currentReleaseRevision();
        pointerCancellationPriorDatabase = fetch(repositoryId + ".db");

        Path repositoryReferences = registry.dataDirectory().resolve("references").resolve(repositoryId);
        Path stagingRoot = repositoryReferences.resolve("staging");
        Files.createDirectories(stagingRoot);
        Path commits = repositoryReferences.resolve("commits");
        Files.createDirectories(commits);
        pointerCancellationClaim = commits.resolve("claim");
        pointerCancellationClaimChannel = FileChannel.open(pointerCancellationClaim,
            StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        pointerCancellationClaimLock = pointerCancellationClaimChannel.lock();

        try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
            stagingRoot.register(watcher, StandardWatchEventKinds.ENTRY_CREATE);
            pointerCancellationRequest = registry.requestAsync("POST",
                "/repository/" + repositoryId + "/packages", packageOnlyBytes,
                "Content-Type", "application/octet-stream");
            var key = watcher.poll(20, TimeUnit.SECONDS);
            if (key == null) {
                throw new AssertionError("current-pointer publication did not create a reference staging session");
            }
            boolean observedSession = false;
            for (var event : key.pollEvents()) {
                if (event.kind() == StandardWatchEventKinds.ENTRY_CREATE
                        && event.context() instanceof Path sessionName) {
                    pointerCancellationSessionDir = stagingRoot.resolve(sessionName);
                    observedSession = true;
                    break;
                }
            }
            key.reset();
            if (!observedSession) {
                throw new AssertionError("reference staging notification did not identify the pointer session");
            }
            if (!pointerCancellationRequest.cancel(true)) {
                throw new AssertionError("pointer-switch HTTP request completed before cancellation");
            }
        }
    }

    @Then("cancellation removes the uncommitted pointer staging, retains the candidate, and preserves the current release")
    public void cancellationCleansPointerSwitch() throws Exception {
        try {
            assertRetainedCandidate(pointerCancelledIdentity, pointerCancelledDigest);
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while ((Files.exists(pointerCancellationSessionDir) || hasUncommittedPointerStaging())
                    && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            if (Files.exists(pointerCancellationSessionDir) || hasUncommittedPointerStaging()) {
                throw new AssertionError("cancelled pointer publication left an uncommitted reference session");
            }
            // Keep the commit claim held through a quiet period so a late retry cannot
            // switch the pointer after the HTTP publisher has observed cancellation.
            Thread.sleep(300);
            if (hasUncommittedPointerStaging()) {
                throw new AssertionError("cancelled pointer publication retried after staging cleanup");
            }
            equal(pointerCancellationPriorRevision, currentReleaseRevision(),
                "current release after pointer-switch cancellation");
            assertUnchanged(fetch(repositoryId + ".db"), pointerCancellationPriorDatabase,
                "current database after pointer-switch cancellation");
            status(registry.request("GET", distributionUrl(packageOnlyName)), 404);
        } finally {
            releasePointerCancellationClaim();
        }
    }

    @When("the current immutable release document is corrupted and the Registry restarts")
    public void corruptCurrentReleaseDocumentAndRestart() throws Exception {
        corruptReleaseSetRevision = currentReleaseRevision();
        byte[] fixture = pacmanFixture("x86_64");
        corruptReleasePackageIdentity = new PacmanPackageIdentity(
            "magrathea-pacman-fixture", "1.0.0-1", "x86_64");
        corruptReleasePackageDigest = new Digest(digest(fixture).substring("sha256:".length()));
        Path releaseSetBlob = registry.dataDirectory().resolve("blobs")
            .resolve(corruptReleaseSetRevision.hex());
        if (!Files.isRegularFile(releaseSetBlob)) {
            throw new AssertionError("current immutable release-set Blob is absent before corruption");
        }
        Files.write(releaseSetBlob, bytes("corrupt immutable Pacman release-set document"));
        registry.restart();
    }

    @Then("distribution reads fail closed with typed 503 and the candidate remains retained")
    public void corruptReleaseSetBlocksDistribution() throws Exception {
        List<String> files = List.of(repositoryId + ".db", repositoryId + ".files",
            corruptReleasePackageIdentity.canonicalFilename());
        for (String file : files) {
            HttpResponse<byte[]> response = registry.request("GET", distributionUrl(file));
            status(response, 503);
            String body = new String(response.body(), StandardCharsets.UTF_8);
            if (!body.contains("PUBLICATION_UNAVAILABLE")) {
                throw new AssertionError("corrupt current release did not return a typed unavailable error");
            }
        }
        assertRetainedCandidate(corruptReleasePackageIdentity, corruptReleasePackageDigest);
        Long corruptDocumentSize = registry.bean(BlobStore.class).size(corruptReleaseSetRevision)
            .block(Duration.ofSeconds(30));
        if (corruptDocumentSize == null) {
            throw new AssertionError("corrupt release-set bytes unexpectedly disappeared");
        }
    }

    @When("another Registry instance starts while staged Blob, reference and Upload Session files exist")
    public void startAnotherInstanceWithLiveStaging() throws Exception {
        Path data = registry.dataDirectory();
        Path blobs = data.resolve("blobs");
        Files.createDirectories(blobs);
        blobRecoveryTemporaryFile = blobs.resolve("blob-live-instance.tmp");
        Files.write(blobRecoveryTemporaryFile, bytes("active Blob staging"));

        Path repositoryReferences = data.resolve("references").resolve(repositoryId);
        interruptedPointerSession = repositoryReferences.resolve("staging").resolve("999999999999999999");
        Files.createDirectories(interruptedPointerSession.resolve("pacman"));
        Files.writeString(interruptedPointerSession.resolve("pacman/current-release.json"), "a".repeat(64));
        Path commits = repositoryReferences.resolve("commits");
        Files.createDirectories(commits);
        interruptedPointerClaim = commits.resolve("claim");
        Files.createFile(interruptedPointerClaim);

        Path uploads = data.resolve("uploads");
        Files.createDirectories(uploads);
        liveInstanceUpload = uploads.resolve("c1b70a0d-08a7-4a15-8a4c-3e12a5aabfac.staged");
        Files.write(liveInstanceUpload, bytes("active Upload Session"));

        registry.startSiblingInstance();
    }

    @Then("its startup recovery preserves all staging owned by the active instance")
    public void secondInstancePreservesLiveStaging() throws Exception {
        for (Path staging : List.of(blobRecoveryTemporaryFile, interruptedPointerSession,
                interruptedPointerClaim, liveInstanceUpload)) {
            if (!Files.exists(staging)) {
                throw new AssertionError("second Registry startup removed staging used by the live instance: "
                    + staging);
            }
        }
    }

    @When("a partial streamed Blob temporary file remains before Registry restart")
    public void restartWithPartialBlobTemporaryFile() throws Exception {
        blobRecoveryPriorRevision = currentReleaseRevision();
        blobRecoveryPriorDatabase = fetch(repositoryId + ".db");
        Path blobDirectory = registry.dataDirectory().resolve("blobs");
        Files.createDirectories(blobDirectory);
        blobRecoveryTemporaryFile = blobDirectory.resolve("blob-interrupted-stream.tmp");
        Files.write(blobRecoveryTemporaryFile, bytes("partial streamed Blob data before simulated process stop"));
        registry.restart();
    }

    @Then("startup recovery removes the partial Blob temporary file and preserves the current release")
    public void startupCleansPartialBlobTemporaryFile() throws Exception {
        if (Files.exists(blobRecoveryTemporaryFile)) {
            throw new AssertionError("startup recovery left an interrupted Blob-store temporary file");
        }
        equal(blobRecoveryPriorRevision, currentReleaseRevision(),
            "current revision after partial Blob recovery");
        assertUnchanged(fetch(repositoryId + ".db"), blobRecoveryPriorDatabase,
            "database after partial Blob recovery");
        HttpResponse<byte[]> packageResponse = registry.request("GET", distributionUrl(packageOnlyName));
        status(packageResponse, 200);
        assertUnchanged(packageResponse.body(), pacmanFixture(architecture),
            "package after partial Blob recovery");
        PacmanPackageIdentity identity = new PacmanPackageIdentity(
            "magrathea-pacman-fixture", "1.0.0-1", architecture);
        assertRetainedCandidate(identity,
            new Digest(digest(pacmanFixture(architecture)).substring("sha256:".length())));
    }

    @When("the Registry restarts with an uncommitted current-pointer reference session")
    public void restartWithUncommittedPointerSession() throws Exception {
        interruptedPointerPriorRevision = currentReleaseRevision();
        interruptedPointerPriorDatabase = fetch(repositoryId + ".db");
        Path repositoryReferences = registry.dataDirectory().resolve("references").resolve(repositoryId);
        interruptedPointerSession = repositoryReferences.resolve("staging").resolve("999999999999999999");
        Files.createDirectories(interruptedPointerSession.resolve("pacman"));
        Files.writeString(interruptedPointerSession.resolve("pacman/current-release.json"),
            "a".repeat(64));
        Path commits = repositoryReferences.resolve("commits");
        Files.createDirectories(commits);
        // Publication leaves this persistent lock path behind; it is orphaned once the
        // owning process closes and startup recovery must safely remove it.
        interruptedPointerClaim = commits.resolve("claim");
        registry.restart();
    }

    @Then("startup recovery removes the uncommitted pointer session and stale claim while preserving the current release")
    public void startupRecoversUncommittedPointerSession() throws Exception {
        if (Files.exists(interruptedPointerSession)) {
            throw new AssertionError("startup retained an uncommitted current-pointer session");
        }
        if (Files.exists(interruptedPointerClaim)) {
            throw new AssertionError("startup retained an orphan current-pointer commit claim");
        }
        equal(interruptedPointerPriorRevision, currentReleaseRevision(),
            "current release after uncommitted pointer-session recovery");
        assertUnchanged(fetch(repositoryId + ".db"), interruptedPointerPriorDatabase,
            "current database after uncommitted pointer-session recovery");
    }

    private boolean hasUncommittedPointerStaging() throws Exception {
        Path repositoryReferences = registry.dataDirectory().resolve("references").resolve(repositoryId);
        Path stagingRoot = repositoryReferences.resolve("staging");
        Path commits = repositoryReferences.resolve("commits");
        if (!Files.isDirectory(stagingRoot)) {
            return false;
        }
        try (var sessions = Files.list(stagingRoot)) {
            return sessions.anyMatch(session -> Files.isDirectory(session)
                && !Files.exists(commits.resolve(session.getFileName() + ".commit")));
        }
    }

    private void awaitRegularFile(Path path, Duration timeout,
            CompletableFuture<HttpResponse<byte[]>> request, String failureMessage) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!Files.isRegularFile(path) && System.nanoTime() < deadline) {
            if (request.isDone()) {
                try {
                    HttpResponse<byte[]> response = request.join();
                    throw new AssertionError(failureMessage + " (HTTP " + response.statusCode() + ")");
                } catch (java.util.concurrent.CompletionException failure) {
                    throw new AssertionError(failureMessage, failure);
                }
            }
            Thread.sleep(10);
        }
        if (!Files.isRegularFile(path)) {
            throw new AssertionError(failureMessage);
        }
    }

    private Path awaitBlobTemporaryFile(long minimumSize, long maximumSize, Duration timeout)
            throws Exception {
        Path blobDirectory = registry.dataDirectory().resolve("blobs");
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            try (var entries = Files.list(blobDirectory)) {
                Path partial = entries.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().startsWith("blob-")
                        && path.getFileName().toString().endsWith(".tmp"))
                    .filter(path -> {
                        try {
                            long size = Files.size(path);
                            return size >= minimumSize && size < maximumSize;
                        } catch (java.io.IOException failure) {
                            return false;
                        }
                    })
                    .findFirst().orElse(null);
                if (partial != null) {
                    return partial;
                }
            }
            if (metadataBlobCancellationRequest != null && metadataBlobCancellationRequest.isDone()) {
                throw new AssertionError("metadata-Blob publication completed before cancellation");
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Registry did not begin streaming generated metadata into Blob storage");
    }

    private void awaitNoBlobTemporaryFiles(Duration timeout) throws Exception {
        Path blobDirectory = registry.dataDirectory().resolve("blobs");
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            boolean temporary;
            try (var entries = Files.list(blobDirectory)) {
                temporary = entries.anyMatch(path -> path.getFileName().toString().startsWith("blob-")
                    && path.getFileName().toString().endsWith(".tmp"));
            }
            if (!temporary) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("metadata-Blob cancellation left a partial Blob-store file");
    }

    private boolean hasGenerationWorkspace(Path workspaceRoot) throws Exception {
        if (!Files.isDirectory(workspaceRoot)) {
            return false;
        }
        try (var entries = Files.list(workspaceRoot)) {
            return entries.anyMatch(path -> path.getFileName().toString().startsWith("generation-"));
        }
    }

    @When("a publisher cancels a package-only request after the Registry has staged request bytes")
    public void cancelIncompletePackagePublication() throws Exception {
        architecture = "x86_64";
        byte[] partial = Arrays.copyOf(pacmanFixture("x86_64"), 128);
        CountDownLatch firstBufferEmitted = new CountDownLatch(1);
        CountDownLatch publisherCancelled = new CountDownLatch(1);
        AtomicBoolean emitted = new AtomicBoolean();
        HttpRequest.BodyPublisher body = new HttpRequest.BodyPublisher() {
            @Override
            public long contentLength() {
                return -1;
            }

            @Override
            public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
                subscriber.onSubscribe(new Flow.Subscription() {
                    @Override
                    public void request(long count) {
                        if (count <= 0) {
                            subscriber.onError(new IllegalArgumentException("non-positive demand"));
                        } else if (emitted.compareAndSet(false, true)) {
                            subscriber.onNext(ByteBuffer.wrap(partial.clone()));
                            firstBufferEmitted.countDown();
                        }
                    }

                    @Override
                    public void cancel() {
                        publisherCancelled.countDown();
                    }
                });
            }
        };
        CompletableFuture<HttpResponse<byte[]>> request = registry.requestAsync("POST",
            "/repository/" + repositoryId + "/packages", body,
            "Content-Type", "application/octet-stream");
        if (!firstBufferEmitted.await(10, TimeUnit.SECONDS)) {
            request.cancel(true);
            throw new AssertionError("HTTP client did not emit the partial package body");
        }
        awaitStagedUploadSize(partial.length, Duration.ofSeconds(15));
        if (!request.cancel(true)) {
            throw new AssertionError("incomplete package-only HTTP request was not cancellable");
        }
        cancelledPublicationPublisherObservedCancel = publisherCancelled.await(10, TimeUnit.SECONDS);
        awaitNoStagedUploads(Duration.ofSeconds(15));
    }

    @Then("cancellation removes the staged upload without retaining a candidate or changing the current release")
    public void cancellationCleansPackagePublication() throws Exception {
        if (!cancelledPublicationPublisherObservedCancel) {
            throw new AssertionError("HTTP cancellation did not reach the request-body publisher");
        }
        Path uploadDirectory = registry.dataDirectory().resolve("uploads");
        if (Files.isDirectory(uploadDirectory)) {
            try (var uploads = Files.list(uploadDirectory)) {
                if (uploads.anyMatch(Files::isRegularFile)) {
                    throw new AssertionError("cancelled package-only request left staged bytes");
                }
            }
        }
        Path candidateRoot = registry.dataDirectory().resolve("release-candidates");
        if (Files.isDirectory(candidateRoot)) {
            try (var candidates = Files.walk(candidateRoot)) {
                if (candidates.anyMatch(path -> Files.isRegularFile(path)
                        && path.getFileName().toString().endsWith(".json"))) {
                    throw new AssertionError("cancelled incomplete request retained a release candidate");
                }
            }
        }
        Optional<PacmanCurrentRelease> current = registry.bean(PacmanReleaseSetStore.class)
            .current(repositoryId).block(Duration.ofSeconds(30));
        if (current.isPresent()) {
            throw new AssertionError("cancelled incomplete request changed the current release");
        }
        status(registry.request("GET", distributionUrl(
            new PacmanPackageIdentity("magrathea-pacman-fixture", "1.0.0-1", "x86_64")
                .canonicalFilename())), 404);
    }

    private void awaitStagedUploadSize(long expectedSize, Duration timeout) throws Exception {
        Path uploadDirectory = registry.dataDirectory().resolve("uploads");
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (Files.isDirectory(uploadDirectory)) {
                try (var uploads = Files.list(uploadDirectory)) {
                    if (uploads.anyMatch(path -> {
                        try {
                            return Files.isRegularFile(path) && Files.size(path) >= expectedSize;
                        } catch (java.io.IOException failure) {
                            return false;
                        }
                    })) {
                        return;
                    }
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Registry did not stage the partial package body before cancellation");
    }

    private void awaitNoStagedUploads(Duration timeout) throws Exception {
        Path uploadDirectory = registry.dataDirectory().resolve("uploads");
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            boolean staged = false;
            if (Files.isDirectory(uploadDirectory)) {
                try (var uploads = Files.list(uploadDirectory)) {
                    staged = uploads.anyMatch(Files::isRegularFile);
                }
            }
            if (!staged) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Registry did not discard staged bytes after request cancellation");
    }

    @When("two publishers concurrently submit packages with different Pacman identities")
    public void submitConcurrentDistinctPacmanPackages() throws Exception {
        architecture = "x86_64";
        String[] names = {"magrathea-race-a", "magrathea-race-b"};
        List<byte[]> bodies = new java.util.ArrayList<>();
        List<PacmanPackageIdentity> identities = new java.util.ArrayList<>();
        for (String name : names) {
            String pkginfo = "pkgname = " + name + (char) 10 + "pkgver = 1.0.0-1" + (char) 10
                + "arch = x86_64" + (char) 10;
            byte[] body = syntheticPacman(pkginfo.getBytes(StandardCharsets.UTF_8),
                bytes("payload for " + name));
            bodies.add(body);
            identities.add(new PacmanPackageIdentity(name, "1.0.0-1", "x86_64"));
        }
        concurrentReleaseBodies = List.copyOf(bodies);
        concurrentReleaseIdentities = List.copyOf(identities);
        List<CompletableFuture<HttpResponse<byte[]>>> requests = new java.util.ArrayList<>();
        for (byte[] body : concurrentReleaseBodies) {
            requests.add(CompletableFuture.supplyAsync(() -> {
                try {
                    return registry.request("POST", "/repository/" + repositoryId + "/packages",
                        body, "Content-Type", "application/octet-stream");
                } catch (Exception failure) {
                    throw new java.util.concurrent.CompletionException(failure);
                }
            }));
        }
        CompletableFuture.allOf(requests.toArray(CompletableFuture[]::new))
            .get(Duration.ofMinutes(3).toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        concurrentReleaseResponses = requests.stream().map(CompletableFuture::join).toList();
    }

    @Then("the concurrent publication result is one complete release with every accepted package and both retained candidates")
    public void concurrentPublicationHasCompleteReleaseAndRetainedCandidates() throws Exception {
        List<PacmanPackageIdentity> accepted = new java.util.ArrayList<>();
        int rejected = 0;
        for (int index = 0; index < concurrentReleaseResponses.size(); index++) {
            HttpResponse<byte[]> response = concurrentReleaseResponses.get(index);
            if (response.statusCode() == 201) {
                accepted.add(concurrentReleaseIdentities.get(index));
            } else if (response.statusCode() == 409) {
                rejected++;
                equal("PUBLICATION_CONFLICT",
                    jsonField(new String(response.body(), StandardCharsets.UTF_8), "error"),
                    "concurrent release conflict code");
            } else {
                throw new AssertionError("concurrent package publication returned "
                    + response.statusCode() + ": " + new String(response.body(), StandardCharsets.UTF_8));
            }
        }
        if (accepted.isEmpty() || accepted.size() + rejected != concurrentReleaseIdentities.size()) {
            throw new AssertionError("concurrent publications did not produce a valid CAS outcome");
        }

        PacmanCurrentRelease current = registry.bean(PacmanReleaseSetStore.class).current(repositoryId)
            .block(Duration.ofSeconds(30)).orElseThrow(() ->
                new AssertionError("concurrent publication left no current release"));
        List<PacmanReleasePackage> currentPackages = current.releaseSet().packages();
        equal(accepted.size(), currentPackages.size(), "visible package count after concurrent publication");
        equal(accepted.stream().map(PacmanPackageIdentity::name).collect(java.util.stream.Collectors.toSet()),
            currentPackages.stream().map(item -> item.identity().name())
                .collect(java.util.stream.Collectors.toSet()), "complete current package identities");
        equal(accepted.size() * 2 + 4, current.releaseSet().assets().size(),
            "complete signed release asset count");

        for (int index = 0; index < concurrentReleaseIdentities.size(); index++) {
            PacmanPackageIdentity identity = concurrentReleaseIdentities.get(index);
            Digest packageDigest = new Digest(digest(concurrentReleaseBodies.get(index))
                .substring("sha256:".length()));
            assertRetainedCandidate(identity, packageDigest);
            HttpResponse<byte[]> packageResponse = registry.request("GET", distributionUrl(identity.canonicalFilename()));
            if (accepted.contains(identity)) {
                status(packageResponse, 200);
                assertUnchanged(packageResponse.body(), concurrentReleaseBodies.get(index),
                    "accepted concurrent package");
            } else {
                status(packageResponse, 404);
            }
        }
        byte[] database = fetch(repositoryId + ".db");
        verifyPublishedSignature(database, fetch(repositoryId + ".db.sig"), "concurrent release database");
        Map<String, byte[]> entries = tarGzipEntries(database);
        for (PacmanPackageIdentity identity : accepted) {
            if (!entries.containsKey(identity.name() + "-" + identity.version() + "/desc")) {
                throw new AssertionError("current database omits accepted concurrent package "
                    + identity.name());
            }
        }
    }

    private void assertRetainedCandidate(PacmanPackageIdentity identity, Digest expectedDigest) {
        PacmanReleaseCandidateReservation reservation = registry.bean(PacmanReleaseCandidateStore.class)
            .reserve(repositoryId, identity).block(Duration.ofSeconds(30));
        if (reservation == null) {
            throw new AssertionError("candidate reservation completed without a reservation");
        }
        try {
            PacmanReleaseCandidate candidate = reservation.findPackage().block(Duration.ofSeconds(30));
            if (candidate == null) {
                throw new AssertionError("concurrent candidate was not retained for " + identity.name());
            }
            equal(expectedDigest, candidate.packageDigest(), "retained concurrent candidate digest");
            Long size = registry.bean(BlobStore.class).size(expectedDigest).block(Duration.ofSeconds(30));
            if (size == null || size != candidate.packageSize()) {
                throw new AssertionError("retained concurrent package Blob is absent or has an invalid size");
            }
        } finally {
            reservation.release().block(Duration.ofSeconds(30));
        }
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

    private byte[] collectBytes(Flux<ByteBuffer> content) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        content.doOnNext(buffer -> {
            ByteBuffer copy = buffer.asReadOnlyBuffer();
            byte[] chunk = new byte[copy.remaining()];
            copy.get(chunk);
            try {
                output.write(chunk);
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }).then().block(Duration.ofMinutes(2));
        return output.toByteArray();
    }

    private Map<String, byte[]> tarGzipEntries(byte[] archive) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (TarArchiveInputStream tar = new TarArchiveInputStream(
                new GzipCompressorInputStream(new ByteArrayInputStream(archive)))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                if (!entry.isDirectory()) {
                    entries.put(entry.getName(), tar.readAllBytes());
                }
            }
        }
        return entries;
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

    private void verifyPublishedSignature(byte[] content, byte[] signature, String artifactName)
            throws Exception {
        Path verifyHome = temporaryGpgHome.resolve("verify-home");
        Files.createDirectories(verifyHome);
        Files.setPosixFilePermissions(verifyHome,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        byte[] publicKey = runGpg(temporaryGpgHome, null, "--armor", "--export", gpgFingerprint);
        runGpg(verifyHome, publicKey, "--import");
        Path contentFile = temporaryGpgHome.resolve("published-" + artifactName);
        Path signatureFile = temporaryGpgHome.resolve("published-" + artifactName + ".sig");
        Files.write(contentFile, content);
        Files.write(signatureFile, signature);
        runGpg(verifyHome, null, "--verify", signatureFile.toString(), contentFile.toString());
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

    private Digest currentReleaseRevision() {
        return registry.bean(PacmanReleaseSetStore.class).current(repositoryId)
            .block(Duration.ofSeconds(30))
            .map(PacmanCurrentRelease::revision)
            .orElseThrow(() -> new AssertionError("current Pacman release is absent"));
    }

    private boolean causedBy(Throwable failure, Class<? extends Throwable> type) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }

    private String nativePath(String file) {
        return "os/" + architecture + "/" + file;
    }

    private String distributionUrl(String file) {
        return "/" + repositoryId + "/os/" + architecture + "/" + file;
    }

    private void releasePointerCancellationClaim() throws Exception {
        try {
            if (pointerCancellationClaimLock != null) {
                pointerCancellationClaimLock.release();
                pointerCancellationClaimLock = null;
            }
        } finally {
            if (pointerCancellationClaimChannel != null) {
                pointerCancellationClaimChannel.close();
                pointerCancellationClaimChannel = null;
            }
        }
    }

    @After
    public void cleanup() throws Exception {
        try {
            if (repoAddCancellationPid > 0L) {
                ProcessHandle.of(repoAddCancellationPid).filter(ProcessHandle::isAlive)
                    .ifPresent(ProcessHandle::destroyForcibly);
            }
            if (gpgSigningPid > 0L) {
                ProcessHandle.of(gpgSigningPid).filter(ProcessHandle::isAlive)
                    .ifPresent(ProcessHandle::destroyForcibly);
            }
            releasePointerCancellationClaim();
            if (generatedMetadata != null) {
                generatedMetadata.cleanup().block(Duration.ofSeconds(30));
                generatedMetadata = null;
            }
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
            if (repoAddCancellationDirectory != null && Files.exists(repoAddCancellationDirectory)) {
                try (var paths = Files.walk(repoAddCancellationDirectory)) {
                    for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
            if (metadataBlobCancellationDirectory != null && Files.exists(metadataBlobCancellationDirectory)) {
                try (var paths = Files.walk(metadataBlobCancellationDirectory)) {
                    for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        }
    }
}
