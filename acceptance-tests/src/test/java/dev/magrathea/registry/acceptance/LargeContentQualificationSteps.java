package dev.magrathea.registry.acceptance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.luben.zstd.ZstdOutputStream;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.equal;
import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.header;
import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.status;

/**
 * Explicit large-content qualification glue.
 *
 * <p>The ordinary acceptance suite deliberately uses small payloads. Scenarios tagged
 * {@code @large-qualification} run through a separate, explicitly selected Cucumber runner and
 * use file-backed Java HTTP publishers and subscribers, so neither side of the test harness can
 * hide a whole-object buffer. The runner must be launched with the heap named by the scenario;
 * the first step fails before creating a payload when it is not.</p>
 */
public final class LargeContentQualificationSteps {

    private static final long MEBIBYTE = 1024L * 1024L;
    private static final Duration LARGE_TRANSFER_TIMEOUT = Duration.ofMinutes(30);
    private static final int HASH_BUFFER_BYTES = 1024 * 1024;

    private final RegistryV2HttpFixture registry = new RegistryV2HttpFixture();
    private final StringBuilder evidence = new StringBuilder();
    private final ObjectMapper documents = new ObjectMapper();

    private boolean qualificationStarted;
    private String repositoryId;
    private String architecture;
    private String packageName;
    private String imageName;
    private String evidenceFileName;
    private long qualifiedBytes;
    private long maximumHeapBytes;
    private Path workDirectory;
    private Path source;
    private String expectedDigest;
    private Path signingHome;
    private String signingFingerprint;
    private HttpResponse<byte[]> publication;
    private HttpResponse<byte[]> firstChunk;
    private HttpResponse<byte[]> secondChunk;
    private HttpResponse<byte[]> v2Commit;
    private long firstChunkBytes;
    private long rangeStart;

    @Given("Repository {string} accepts a {int} MiB qualification package for architecture {string} under a {int} MiB maximum heap")
    public void acceptsQualificationPackage(String repository, int mebibytes, String arch,
            int maximumHeapMebibytes) throws Exception {
        repositoryId = repository;
        architecture = arch;
        prepareQualification(mebibytes, maximumHeapMebibytes,
            "pacman-hosted-" + mebibytes + "mib.txt");
    }

    @Given("Pacman Repository {string} accepts a {int} MiB package-only qualification payload under a {int} MiB maximum heap")
    public void acceptsPackageOnlyQualification(String repository, int mebibytes,
            int maximumHeapMebibytes) throws Exception {
        repositoryId = repository;
        architecture = "x86_64";
        preparePacmanPackageQualification(mebibytes, maximumHeapMebibytes);
        registry.requireSigningMode(repositoryId, "disabled");
    }

    @Given("Pacman Repository {string} accepts a {int} MiB signed package-only qualification payload under a {int} MiB maximum heap")
    public void acceptsSignedPackageOnlyQualification(String repository, int mebibytes,
            int maximumHeapMebibytes) throws Exception {
        repositoryId = repository;
        architecture = "x86_64";
        createLargeQualificationSigningAuthority();
        preparePacmanPackageQualification(mebibytes, maximumHeapMebibytes, 2 * 1024,
            "pacman-generated-signed-release-" + mebibytes + "mib.txt");
        registry.requireSigningMode(repositoryId, "server");
    }

    @Given("Pacman Repository {string} rejects a {int} MiB package-only qualification payload above an {int} MiB capacity under a {int} MiB maximum heap")
    public void preparesOverCapacityPacmanQualification(String repository, int mebibytes,
            int capacityMebibytes, int maximumHeapMebibytes) throws Exception {
        repositoryId = repository;
        architecture = "x86_64";
        preparePacmanPackageQualification(mebibytes, maximumHeapMebibytes,
            capacityMebibytes, "pacman-generated-over-capacity-" + mebibytes + "mib.txt");
        registry.requireSigningMode(repositoryId, "disabled");
    }

    @When("a publisher attempts to stream the over-capacity Pacman qualification package")
    public void streamsOverCapacityPacmanQualificationPackage() throws Exception {
        long started = System.nanoTime();
        publication = registry.request("POST", "/repository/" + repositoryId + "/packages",
            source, LARGE_TRANSFER_TIMEOUT, "Content-Type", "application/octet-stream");
        appendEvidence("publicationStatus", publication.statusCode());
        appendEvidence("publicationMillis", elapsedMillis(started));
    }

    @When("a publisher streams the over-capacity Pacman qualification package without Content-Length")
    public void streamsOverCapacityPacmanQualificationWithoutContentLength() throws Exception {
        long started = System.nanoTime();
        publication = registry.requestWithoutContentLength("POST",
            "/repository/" + repositoryId + "/packages", source, LARGE_TRANSFER_TIMEOUT,
            "Content-Type", "application/octet-stream");
        appendEvidence("requestContentLength", "absent");
        appendEvidence("publicationStatus", publication.statusCode());
        appendEvidence("publicationMillis", elapsedMillis(started));
    }

    @Then("the generated-release route rejects the package with typed 413 before retaining or publishing it")
    public void rejectsOverCapacityPacmanQualification() throws Exception {
        status(publication, 413);
        equal("PAYLOAD_TOO_LARGE", documents.readTree(publication.body()).path("error").asText(),
            "generated-release capacity error");
        String digestHex = expectedDigest.substring("sha256:".length());
        if (Files.exists(registry.dataDirectory().resolve("blobs").resolve(digestHex))) {
            throw new AssertionError("over-capacity package Blob was persisted");
        }
        if (Files.exists(registry.dataDirectory().resolve("release-candidates").resolve(digestHex + ".json"))) {
            throw new AssertionError("over-capacity package candidate was persisted");
        }
        status(registry.request("GET", distributionPath(packageName)), 404);
        status(registry.request("GET", "/" + repositoryId + "/os/" + architecture
            + "/" + repositoryId + ".db"), 404);
        appendEvidence("reportedError", "PAYLOAD_TOO_LARGE");
    }

    @When("a publisher streams the generated Pacman qualification package to the package-only route")
    public void streamsGeneratedPacmanQualificationPackage() throws Exception {
        long started = System.nanoTime();
        publication = registry.request("POST", "/repository/" + repositoryId + "/packages",
            source, LARGE_TRANSFER_TIMEOUT, "Content-Type", "application/octet-stream");
        appendEvidence("publicationStatus", publication.statusCode());
        appendEvidence("publicationMillis", elapsedMillis(started));
    }

    @Then("the Registry publishes the generated Pacman release with its computed digest and inspected identity")
    public void publishesGeneratedPacmanQualificationPackage() throws Exception {
        status(publication, 201);
        String digestHex = expectedDigest.substring("sha256:".length());
        Path candidateFile = registry.dataDirectory().resolve("release-candidates")
            .resolve(digestHex + ".json");
        if (!Files.isRegularFile(candidateFile)) {
            throw new AssertionError("generated qualification release candidate was not retained");
        }
        var candidate = documents.readTree(candidateFile.toFile());
        equal(expectedDigest, candidate.path("candidateId").asText(),
            "generated qualification candidate digest");
        equal("magrathea-large-qualification", candidate.path("packageName").asText(),
            "generated qualification package name");
        equal("1.0.0-1", candidate.path("packageVersion").asText(),
            "generated qualification package version");
        equal(architecture, candidate.path("architecture").asText(),
            "generated qualification architecture");
        equal("os/" + architecture + "/" + packageName, candidate.path("nativePath").asText(),
            "generated qualification canonical path");
        equal(qualifiedBytes, candidate.path("packageSize").asLong(),
            "generated qualification candidate package size");
        Path blob = registry.dataDirectory().resolve("blobs").resolve(digestHex);
        if (!Files.isRegularFile(blob) || Files.size(blob) != qualifiedBytes) {
            throw new AssertionError("generated qualification package Blob is absent or has wrong size");
        }
        appendEvidence("reportedDigest", candidate.path("candidateId").asText());
        appendEvidence("servedArchiveBytes", qualifiedBytes);
    }

    @Then("the Registry serves the generated Pacman package bytes unchanged")
    public void servesGeneratedPacmanQualificationPackage() throws Exception {
        qualifyWhole(distributionPath(packageName), "pacman-generated-release");
    }

    @Then("the generated database and file listing index the large Pacman payload")
    public void generatedMetadataIndexesLargePacmanPayload() throws Exception {
        verifyGeneratedPacmanMetadata();
    }

    @Then("the signed Pacman package and generated repository metadata signatures verify")
    public void signedPacmanPackageAndMetadataSignaturesVerify() throws Exception {
        if (signingHome == null || signingFingerprint == null) {
            throw new AssertionError("Signed Pacman qualification has no external GPG authority");
        }
        Path packageSignature = workDirectory.resolve("large-package.sig");
        HttpResponse<Path> packageResponse = registry.download(distributionPath(packageName + ".sig"),
            packageSignature, LARGE_TRANSFER_TIMEOUT);
        requireStatus(packageResponse, 200);
        verifyGpgSignature(packageSignature, source, "package");

        String metadataBase = "/" + repositoryId + "/os/" + architecture + "/" + repositoryId;
        for (String suffix : List.of(".db", ".files")) {
            Path content = workDirectory.resolve("signed-metadata" + suffix);
            Path signature = workDirectory.resolve("signed-metadata" + suffix + ".sig");
            requireStatus(registry.download(metadataBase + suffix, content, LARGE_TRANSFER_TIMEOUT), 200);
            requireStatus(registry.download(metadataBase + suffix + ".sig", signature,
                LARGE_TRANSFER_TIMEOUT), 200);
            verifyGpgSignature(signature, content, suffix);
        }
        appendEvidence("packageAndMetadataSignatures", "verified before/after restart");
    }

    @Then("the Registry serves the generated Pacman package range from byte {long} to the end unchanged")
    public void servesGeneratedPacmanRange(long from) throws Exception {
        rangeStart = from;
        qualifyRange(distributionPath(packageName), "pacman-generated-before-restart", from);
    }

    @When("the Registry restarts over the generated Pacman release qualification data")
    public void restartsGeneratedPacmanQualification() {
        registry.restart();
        registry.requireMounted(repositoryId);
    }

    @Then("after restart the Registry serves the generated Pacman package range from byte {long} unchanged")
    public void servesGeneratedPacmanRangeAfterRestart(long from) throws Exception {
        equal(rangeStart, from, "generated Pacman restart range start");
        qualifyRange(distributionPath(packageName), "pacman-generated-after-restart", from);
    }

    @Then("the generated-release qualification leaves no transient package staging files")
    public void generatedReleaseLeavesNoTransientFiles() throws Exception {
        for (String directory : List.of("uploads", "inspections")) {
            Path root = registry.dataDirectory().resolve(directory);
            if (Files.exists(root)) {
                try (var paths = Files.walk(root)) {
                    long files = paths.filter(Files::isRegularFile).count();
                    equal(0L, files, "transient files remaining under " + directory);
                }
            }
        }
        Path workspaceRoot = registry.dataDirectory().resolve("pacman-metadata-work");
        if (Files.isDirectory(workspaceRoot)) {
            try (var paths = Files.list(workspaceRoot)) {
                if (paths.anyMatch(path -> path.getFileName().toString().startsWith("generation-"))) {
                    throw new AssertionError("metadata generation workspace survived qualification");
                }
            }
        }
    }

    @When("a publisher streams the qualification package {string} through the hosted artifact route")
    public void streamsQualificationPackage(String file) throws Exception {
        packageName = file;
        long started = System.nanoTime();
        publication = registry.request("PUT",
            "/repository/" + repositoryId + "/" + nativePath(file), source,
            LARGE_TRANSFER_TIMEOUT, "Content-Type", "application/octet-stream");
        appendEvidence("publicationStatus", publication.statusCode());
        appendEvidence("publicationMillis", elapsedMillis(started));
    }

    @Then("the Registry publishes the qualification package with its Registry-computed digest")
    public void publishesQualificationPackage() throws Exception {
        status(publication, 201);
        String reported = documents.readTree(publication.body()).path("digest").asText();
        equal(expectedDigest, reported, "qualification publication digest");
        appendEvidence("reportedDigest", reported);
    }

    @Then("the Registry serves the {int} MiB qualification package bytes unchanged")
    public void servesQualificationPackage(int mebibytes) throws Exception {
        long expectedBytes = Math.multiplyExact((long) mebibytes, MEBIBYTE);
        equal(qualifiedBytes, expectedBytes, "qualified byte count");
        qualifyWhole(distributionPath(packageName), "hosted");
    }

    @Then("the Registry serves the qualification package from byte {long} to the end with 206 and unchanged bytes")
    public void servesDeepQualificationRange(long from) throws Exception {
        rangeStart = from;
        qualifyRange(distributionPath(packageName), "before-restart", from);
    }

    @Given("Registry V2 image {string} accepts a {int} MiB {word} qualification Blob under a {int} MiB maximum heap")
    public void acceptsV2QualificationBlob(String image, int mebibytes, String mode,
            int maximumHeapMebibytes) throws Exception {
        if (!mode.equals("monolithic") && !mode.equals("chunked")) {
            throw new AssertionError("Unsupported Registry V2 qualification mode: " + mode);
        }
        int repositorySeparator = image.indexOf('/');
        if (repositorySeparator <= 0 || repositorySeparator == image.length() - 1) {
            throw new AssertionError("Registry V2 qualification image has no Repository/image split: "
                + image);
        }
        imageName = image;
        repositoryId = image.substring(0, repositorySeparator);
        prepareQualification(mebibytes, maximumHeapMebibytes,
            "registry-v2-" + mode + "-" + mebibytes + "mib.txt");
        appendEvidence("v2Mode", mode);
        appendEvidence("imageName", imageName);
    }

    @When("a client commits the qualification Blob in one final PUT")
    public void commitsQualificationBlobInFinalPut() throws Exception {
        String location = startV2Session();
        long started = System.nanoTime();
        v2Commit = registry.request("PUT", location + "?digest=" + expectedDigest, source,
            LARGE_TRANSFER_TIMEOUT, "Content-Type", "application/octet-stream");
        appendEvidence("commitStatus", v2Commit.statusCode());
        appendEvidence("commitMillis", elapsedMillis(started));
    }

    @Then("the Registry commits the qualification Blob with its client-computed Digest")
    public void commitsQualificationBlob() {
        status(v2Commit, 201);
        equal(expectedDigest, header(v2Commit, "Docker-Content-Digest"),
            "qualified Blob Digest");
    }

    @When("a client appends the qualification Blob in chunks of {int} MiB and {int} MiB and commits it")
    public void appendsQualificationBlobInChunks(int prefixMebibytes, int suffixMebibytes)
            throws Exception {
        long prefixBytes = Math.multiplyExact((long) prefixMebibytes, MEBIBYTE);
        long suffixBytes = Math.multiplyExact((long) suffixMebibytes, MEBIBYTE);
        firstChunkBytes = prefixBytes;
        equal(qualifiedBytes, prefixBytes + suffixBytes, "qualification chunk total");
        Path prefix = workDirectory.resolve("prefix.chunk");
        Path suffix = workDirectory.resolve("suffix.chunk");
        long splitStarted = System.nanoTime();
        copyRange(source, prefix, 0, prefixBytes);
        copyRange(source, suffix, prefixBytes, suffixBytes);
        appendEvidence("chunkSplitMillis", elapsedMillis(splitStarted));

        String location = startV2Session();
        long firstStarted = System.nanoTime();
        firstChunk = registry.request("PATCH", location, prefix, LARGE_TRANSFER_TIMEOUT,
            "Content-Type", "application/octet-stream", "Content-Range",
            "0-" + (prefixBytes - 1));
        appendEvidence("firstChunkStatus", firstChunk.statusCode());
        appendEvidence("firstChunkMillis", elapsedMillis(firstStarted));

        long secondStarted = System.nanoTime();
        secondChunk = registry.request("PATCH", location, suffix, LARGE_TRANSFER_TIMEOUT,
            "Content-Type", "application/octet-stream", "Content-Range",
            prefixBytes + "-" + (qualifiedBytes - 1));
        appendEvidence("secondChunkStatus", secondChunk.statusCode());
        appendEvidence("secondChunkMillis", elapsedMillis(secondStarted));

        long commitStarted = System.nanoTime();
        v2Commit = registry.request("PUT", location + "?digest=" + expectedDigest,
            LARGE_TRANSFER_TIMEOUT, "Content-Type", "application/octet-stream");
        appendEvidence("commitStatus", v2Commit.statusCode());
        appendEvidence("commitMillis", elapsedMillis(commitStarted));
        Files.delete(prefix);
        Files.delete(suffix);
    }

    @Then("the Registry acknowledges both qualification chunks and commits their client-computed Digest")
    public void acknowledgesQualificationChunksAndCommits() {
        status(firstChunk, 202);
        status(secondChunk, 202);
        equal("0-" + (firstChunkBytes - 1), header(firstChunk, "Range"),
            "first qualification chunk range");
        equal("0-" + (qualifiedBytes - 1), header(secondChunk, "Range"),
            "accumulated qualification chunk range");
        status(v2Commit, 201);
        equal(expectedDigest, header(v2Commit, "Docker-Content-Digest"),
            "chunked qualified Blob Digest");
    }

    @Then("Registry V2 serves the {int} MiB qualification Blob bytes unchanged")
    public void servesV2QualificationBlob(int mebibytes) throws Exception {
        long expectedBytes = Math.multiplyExact((long) mebibytes, MEBIBYTE);
        equal(qualifiedBytes, expectedBytes, "qualified V2 byte count");
        qualifyWhole(v2BlobPath(), "v2");
    }

    @Then("Registry V2 still serves the qualification Blob from byte {long} unchanged")
    public void servesV2QualificationRangeAfterRestart(long from) throws Exception {
        rangeStart = from;
        qualifyRange(v2BlobPath(), "v2-after-restart", from);
    }

    @When("the Registry restarts over the qualification data directory")
    public void restartsOverQualificationData() {
        long started = System.nanoTime();
        registry.restart();
        registry.requireMounted(repositoryId);
        appendEvidence("restartMillis", elapsedMillis(started));
    }

    @Then("the Registry still serves the qualification package range from byte {long} unchanged")
    public void servesQualificationRangeAfterRestart(long from) throws Exception {
        equal(rangeStart, from, "restart range start");
        qualifyRange(distributionPath(packageName), "after-restart", from);
    }

    @Then("the qualification leaves no staged upload files")
    public void leavesNoStagedUploadFiles() throws Exception {
        Path uploads = registry.dataDirectory().resolve("uploads");
        long staged;
        if (!Files.exists(uploads)) {
            staged = 0;
        } else {
            try (var paths = Files.walk(uploads)) {
                staged = paths.filter(Files::isRegularFile).count();
            }
        }
        equal(0L, staged, "staged upload files after qualification");
        appendEvidence("stagedFiles", staged);
    }

    private void prepareQualification(int mebibytes, int maximumHeapMebibytes,
            String evidenceName) throws Exception {
        prepareQualificationContext(mebibytes, maximumHeapMebibytes, evidenceName,
            2L * 1024 * MEBIBYTE);
        source = workDirectory.resolve("source.bin");
        long started = System.nanoTime();
        expectedDigest = writeDeterministicContent(source, qualifiedBytes);
        recordGeneratedContent(elapsedMillis(started));
    }

    private void preparePacmanPackageQualification(int mebibytes, int maximumHeapMebibytes)
            throws Exception {
        preparePacmanPackageQualification(mebibytes, maximumHeapMebibytes, 2 * 1024,
            "pacman-generated-release-" + mebibytes + "mib.txt");
    }

    private void preparePacmanPackageQualification(int mebibytes, int maximumHeapMebibytes,
            int uploadCapacityMebibytes, String evidenceName) throws Exception {
        long uploadCapacityBytes = Math.multiplyExact((long) uploadCapacityMebibytes, MEBIBYTE);
        prepareQualificationContext(mebibytes, maximumHeapMebibytes, evidenceName,
            uploadCapacityBytes);
        packageName = "magrathea-large-qualification-1.0.0-1-" + architecture + ".pkg.tar.zst";
        source = workDirectory.resolve(packageName);
        long payloadBytes = qualifiedBytes;
        long started = System.nanoTime();
        expectedDigest = writeDeterministicPacmanPackage(source, payloadBytes);
        qualifiedBytes = Files.size(source);
        appendEvidence("uncompressedPayloadBytes", payloadBytes);
        recordGeneratedContent(elapsedMillis(started));
    }

    private void createLargeQualificationSigningAuthority() throws Exception {
        signingHome = Files.createTempDirectory("registry-pacman-large-signing-");
        Files.setPosixFilePermissions(signingHome,
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runGpg(signingHome, "--pinentry-mode", "loopback", "--passphrase", "",
            "--quick-generate-key", "Magrathea Pacman Large Qualification <pacman-large@invalid>",
            "ed25519", "sign", "0");
        String keys = new String(runGpg(signingHome, "--with-colons", "--fingerprint",
            "--list-secret-keys", "pacman-large@invalid"), StandardCharsets.UTF_8);
        signingFingerprint = keys.lines().filter(line -> line.startsWith("fpr:"))
            .map(line -> line.split(":", -1)).map(fields -> fields[9])
            .findFirst().orElseThrow(() -> new AssertionError("GPG did not expose a signing fingerprint"));
        registry.withProperty("registry.pacman.signing.gpg.home", signingHome.toString());
        registry.withProperty("registry.pacman.signing.gpg.key-id", signingFingerprint);
    }

    private byte[] runGpg(Path home, String... arguments) throws Exception {
        var command = new java.util.ArrayList<String>();
        command.add("gpg");
        command.add("--homedir");
        command.add(home.toString());
        command.add("--batch");
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        byte[] output = process.getInputStream().readAllBytes();
        if (!process.waitFor(15, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            throw new AssertionError("GPG qualification command exceeded its timeout");
        }
        if (process.exitValue() != 0) {
            throw new AssertionError("GPG qualification command failed with exit code "
                + process.exitValue());
        }
        return output;
    }

    private void verifyGpgSignature(Path signature, Path content, String label) throws Exception {
        runGpg(signingHome, "--verify", signature.toString(), content.toString());
        appendEvidence(label + "Signature", "verified");
    }

    private void prepareQualificationContext(int mebibytes, int maximumHeapMebibytes,
            String evidenceName, long uploadCapacityBytes) throws Exception {
        qualifiedBytes = Math.multiplyExact((long) mebibytes, MEBIBYTE);
        maximumHeapBytes = Runtime.getRuntime().maxMemory();
        long declaredMaximum = Math.multiplyExact((long) maximumHeapMebibytes, MEBIBYTE);
        if (maximumHeapBytes > declaredMaximum + 4 * MEBIBYTE) {
            throw new AssertionError("Large-content qualification was not launched with the "
                + maximumHeapMebibytes + " MiB maximum heap: Runtime.maxMemory()="
                + maximumHeapBytes);
        }
        evidenceFileName = evidenceName;
        registry.withProperty("spring.codec.max-in-memory-size", "1MB");
        registry.withProperty("registry.upload.max-size", String.valueOf(uploadCapacityBytes));
        registry.start();
        registry.requireMounted(repositoryId);
        qualificationStarted = true;

        Path target = Path.of("target").toAbsolutePath();
        Files.createDirectories(target);
        workDirectory = Files.createTempDirectory(target, "large-content-qualification-");
    }

    private void recordGeneratedContent(long generationMillis) throws Exception {
        appendEvidence("generatedBytes", qualifiedBytes);
        appendEvidence("generatedDigest", expectedDigest);
        appendEvidence("generationMillis", generationMillis);
        appendEvidence("maximumHeapBytes", maximumHeapBytes);
        appendEvidence("javaVersion", System.getProperty("java.version"));
        appendEvidence("host", InetAddress.getLocalHost().getHostName());
        appendEvidence("startedAt", Instant.now());
    }

    private String startV2Session() throws Exception {
        HttpResponse<byte[]> started = registry.request("POST",
            "/v2/" + imageName + "/blobs/uploads/");
        status(started, 202);
        String location = header(started, "Location");
        appendEvidence("uploadLocation", location);
        return location;
    }

    private void qualifyWhole(String resourcePath, String phase) throws Exception {
        Path downloaded = workDirectory.resolve("served-whole-" + phase + ".bin");
        long started = System.nanoTime();
        HttpResponse<Path> response = registry.download(resourcePath, downloaded,
            LARGE_TRANSFER_TIMEOUT);
        requireStatus(response, 200);
        equal(String.valueOf(qualifiedBytes), header(response, "Content-Length"),
            phase + " qualification Content-Length");
        equal(qualifiedBytes, Files.size(downloaded), phase + " served qualification byte count");
        String servedDigest = digest(downloaded);
        equal(expectedDigest, servedDigest, phase + " served qualification digest");
        appendEvidence(phase + "WholeReadStatus", response.statusCode());
        appendEvidence(phase + "WholeReadDigest", servedDigest);
        appendEvidence(phase + "WholeReadMillis", elapsedMillis(started));
        Files.delete(downloaded);
    }

    private void qualifyRange(String resourcePath, String phase, long from) throws Exception {
        if (from < 0 || from >= qualifiedBytes) {
            throw new AssertionError("qualification range start outside content: " + from);
        }
        long length = qualifiedBytes - from;
        Path downloaded = workDirectory.resolve("served-range-" + phase + ".bin");
        long started = System.nanoTime();
        HttpResponse<Path> response = registry.download(resourcePath, downloaded,
            LARGE_TRANSFER_TIMEOUT, "Range", "bytes=" + from + "-");
        requireStatus(response, 206);
        equal("bytes " + from + "-" + (qualifiedBytes - 1) + "/" + qualifiedBytes,
            header(response, "Content-Range"), phase + " Content-Range");
        equal(String.valueOf(length), header(response, "Content-Length"),
            phase + " Content-Length");
        equal(length, Files.size(downloaded), phase + " served range length");
        String expectedRangeDigest = digest(source, from, length);
        String servedRangeDigest = digest(downloaded);
        equal(expectedRangeDigest, servedRangeDigest, phase + " served range digest");
        appendEvidence(phase + "RangeStatus", response.statusCode());
        appendEvidence(phase + "RangeBytes", length);
        appendEvidence(phase + "RangeDigest", servedRangeDigest);
        appendEvidence(phase + "RangeMillis", elapsedMillis(started));
        Files.delete(downloaded);
    }

    private String writeDeterministicPacmanPackage(Path path, long payloadBytes) throws Exception {
        String pkgName = "magrathea-large-qualification";
        String payloadPath = "usr/share/magrathea/large-qualification-payload.bin";
        byte[] pkgInfo = ("pkgname = " + pkgName + "\n"
            + "pkgbase = " + pkgName + "\n"
            + "pkgver = 1.0.0-1\n"
            + "pkgdesc = Large generated-release qualification payload\n"
            + "url = https://invalid.example/\n"
            + "builddate = 1792300000\n"
            + "packager = Registry Qualification <qualification@invalid>\n"
            + "size = " + payloadBytes + "\n"
            + "arch = " + architecture + "\n"
            + "license = MIT\n").getBytes(StandardCharsets.UTF_8);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[HASH_BUFFER_BYTES];
        Random random = new Random(0x5EED_1200_64L);
        try (var fileOutput = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
                var digestedOutput = new DigestOutputStream(fileOutput, digest);
                var zstd = new ZstdOutputStream(digestedOutput).setLevel(1);
                var archive = new TarArchiveOutputStream(zstd)) {
            TarArchiveEntry metadata = new TarArchiveEntry(".PKGINFO");
            metadata.setSize(pkgInfo.length);
            metadata.setMode(0644);
            metadata.setModTime(1792300000000L);
            archive.putArchiveEntry(metadata);
            archive.write(pkgInfo);
            archive.closeArchiveEntry();

            TarArchiveEntry payload = new TarArchiveEntry(payloadPath);
            payload.setSize(payloadBytes);
            payload.setMode(0644);
            payload.setModTime(1792300000000L);
            archive.putArchiveEntry(payload);
            long remaining = payloadBytes;
            while (remaining > 0) {
                random.nextBytes(block);
                int count = (int) Math.min(block.length, remaining);
                archive.write(block, 0, count);
                remaining -= count;
            }
            archive.closeArchiveEntry();
        }
        if (Files.size(path) < payloadBytes) {
            throw new AssertionError("generated Pacman archive is smaller than its declared payload");
        }
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    private void verifyGeneratedPacmanMetadata() throws Exception {
        Path database = workDirectory.resolve("generated-release.db");
        Path files = workDirectory.resolve("generated-release.files");
        String basePath = "/" + repositoryId + "/os/" + architecture + "/" + repositoryId;
        HttpResponse<Path> databaseResponse = registry.download(basePath + ".db", database,
            LARGE_TRANSFER_TIMEOUT);
        requireStatus(databaseResponse, 200);
        HttpResponse<Path> filesResponse = registry.download(basePath + ".files", files,
            LARGE_TRANSFER_TIMEOUT);
        requireStatus(filesResponse, 200);
        if (Files.size(database) == 0 || Files.size(files) == 0) {
            throw new AssertionError("generated Pacman database or file listing is empty");
        }
        String packageBase = "magrathea-large-qualification-1.0.0-1";
        String descriptor = new String(readTarGzipEntry(database,
            packageBase + "/desc"), StandardCharsets.UTF_8);
        if (!descriptor.contains("%FILENAME%\n" + packageName + "\n")
                || !descriptor.contains("%ARCH%\n" + architecture + "\n")) {
            throw new AssertionError("generated database does not index the inspected package identity: "
                + descriptor);
        }
        String listing = new String(readTarGzipEntry(files,
            packageBase + "/files"), StandardCharsets.UTF_8);
        if (!listing.contains("usr/share/magrathea/large-qualification-payload.bin")) {
            throw new AssertionError("generated file listing omits the large package payload path");
        }
        appendEvidence("generatedDatabaseBytes", Files.size(database));
        appendEvidence("generatedFileListingBytes", Files.size(files));
    }

    private byte[] readTarGzipEntry(Path archiveFile, String expectedEntry) throws IOException {
        try (InputStream file = Files.newInputStream(archiveFile);
                GzipCompressorInputStream gzip = new GzipCompressorInputStream(file);
                TarArchiveInputStream archive = new TarArchiveInputStream(gzip)) {
            TarArchiveEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                if (entry.getName().equals(expectedEntry)) {
                    return archive.readAllBytes();
                }
            }
        }
        throw new AssertionError("generated Pacman metadata omits " + expectedEntry);
    }

    private String writeDeterministicContent(Path path, long size) throws Exception {
        byte[] block = new byte[HASH_BUFFER_BYTES];
        new Random(0x5EED_1200_64L).nextBytes(block);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var output = new BufferedOutputStream(Files.newOutputStream(path), HASH_BUFFER_BYTES)) {
            long remaining = size;
            while (remaining > 0) {
                int count = (int) Math.min(block.length, remaining);
                output.write(block, 0, count);
                digest.update(block, 0, count);
                remaining -= count;
            }
        }
        equal(size, Files.size(path), "generated qualification byte count");
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    private String digest(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[HASH_BUFFER_BYTES];
        try (var input = new BufferedInputStream(Files.newInputStream(path), HASH_BUFFER_BYTES)) {
            int count;
            while ((count = input.read(buffer)) >= 0) {
                if (count != 0) {
                    digest.update(buffer, 0, count);
                }
            }
        }
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    private String digest(Path path, long start, long length) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        ByteBuffer buffer = ByteBuffer.allocate(HASH_BUFFER_BYTES);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            channel.position(start);
            long remaining = length;
            while (remaining > 0) {
                buffer.clear();
                buffer.limit((int) Math.min(buffer.capacity(), remaining));
                int count = channel.read(buffer);
                if (count < 0) {
                    throw new AssertionError("qualification source ended with " + remaining
                        + " range bytes still expected");
                }
                buffer.flip();
                digest.update(buffer);
                remaining -= count;
            }
        }
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    private void copyRange(Path from, Path to, long start, long length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(HASH_BUFFER_BYTES);
        try (FileChannel input = FileChannel.open(from, StandardOpenOption.READ);
                FileChannel output = FileChannel.open(to, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
            input.position(start);
            long remaining = length;
            while (remaining > 0) {
                buffer.clear();
                buffer.limit((int) Math.min(buffer.capacity(), remaining));
                int count = input.read(buffer);
                if (count < 0) {
                    throw new AssertionError("qualification source ended with " + remaining
                        + " chunk bytes still expected");
                }
                buffer.flip();
                while (buffer.hasRemaining()) {
                    output.write(buffer);
                }
                remaining -= count;
            }
        }
        equal(length, Files.size(to), "qualification chunk file length");
    }

    private String v2BlobPath() {
        return "/v2/" + imageName + "/blobs/" + expectedDigest;
    }

    private String nativePath(String file) {
        return "os/" + architecture + "/" + file;
    }

    private String distributionPath(String file) {
        return "/" + repositoryId + "/os/" + architecture + "/" + file;
    }

    private void requireStatus(HttpResponse<?> response, int expected) {
        if (response.statusCode() != expected) {
            throw new AssertionError(response.request().method() + " " + response.uri()
                + ": expected HTTP " + expected + ", got " + response.statusCode());
        }
    }

    private long elapsedMillis(long started) {
        return Duration.ofNanos(System.nanoTime() - started).toMillis();
    }

    private void appendEvidence(String name, Object value) {
        evidence.append(name).append('=').append(value).append(System.lineSeparator());
    }

    @After
    public void cleanupQualification() throws Exception {
        try {
            if (qualificationStarted) {
                appendEvidence("completedAt", Instant.now());
                Path evidenceDirectory = Path.of("target", "large-qualification-evidence").toAbsolutePath();
                Files.createDirectories(evidenceDirectory);
                Files.writeString(evidenceDirectory.resolve(evidenceFileName), evidence);
            }
        } finally {
            try {
                registry.close();
            } finally {
                try {
                    deleteRecursively(workDirectory);
                } finally {
                    deleteRecursively(signingHome);
                }
            }
        }
    }

    private void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
