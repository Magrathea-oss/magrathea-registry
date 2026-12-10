package dev.magrathea.registry.acceptance;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.cucumber.java.After;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.*;

/** Executable upload lifecycle over the real Registry V2 HTTP adapter. */
public class RegistryV2UploadSteps {
    private final RegistryV2HttpFixture registry = new RegistryV2HttpFixture();
    private String name;
    private String location;
    private String prefix;
    private String digest;
    private HttpResponse<byte[]> started;
    private HttpResponse<byte[]> patched;
    private HttpResponse<byte[]> committed;
    private HttpResponse<byte[]> rejected;
    private String otherImage;
    private String attemptedDigest;
    private HttpResponse<byte[]> inspection;
    private final List<HttpResponse<byte[]>> concurrentCommits = new ArrayList<>();
    private CountDownLatch activeBodyRelease;
    private CompletableFuture<HttpResponse<byte[]>> activePatch;
    private String activeUploadId;
    private byte[] activeChunk;

    @Given("an Upload Session for image {string} contains chunk {string}")
    public void uploadWithChunk(String image, String chunk) throws Exception {
        registry.start();
        name = image;
        prefix = chunk;
        started = registry.request("POST", "/v2/" + name + "/blobs/uploads/");
        status(started, 202);
        location = header(started, "Location");
        if (!location.startsWith("/v2/" + name + "/blobs/uploads/")) {
            throw new AssertionError("Upload Location belongs to another image: " + location);
        }
        patched = registry.request("PATCH", location, bytes(chunk), "Content-Type", "application/octet-stream");
        status(patched, 202);
    }

    private byte[] streamed;
    private String streamedDigest;
    private String abandonedUpload;
    private String abandonedDigest;
    private String oversizedLocation;
    private transient HttpResponse<byte[]> oversizedCommit;

    @Given("an Upload Session for image {string} accepts a streamed final body under a lowered in-memory limit with a declared capacity of {int} MiB")
    public void uploadSessionUnderLimits(String image, int capacityMebib) throws Exception {
        name = image;
        registry.withProperty("spring.codec.max-in-memory-size", "1MB");
        registry.withProperty("registry.upload.max-size", String.valueOf(capacityMebib * 1048576L));
        registry.start();
        started = registry.request("POST", "/v2/" + name + "/blobs/uploads/");
        status(started, 202);
        location = header(started, "Location");
    }

    @When("the client commits a final chunk of {int} MiB")
    public void commitMebibFinalChunk(int mebib) throws Exception {
        streamed = pattern(mebib * 1048576);
        streamedDigest = digest(streamed);
        committed = registry.request("PUT", location + "?digest=" + streamedDigest, streamed,
            "Content-Type", "application/octet-stream");
    }

    @Then("the Registry publishes the committed {int} MiB Blob and serves it unchanged")
    public void publishesAndServesCommittedMebibBlob(int mebib) throws Exception {
        status(committed, 201);
        equal(streamedDigest, header(committed, "Docker-Content-Digest"), "committed Docker-Content-Digest");
        HttpResponse<byte[]> served = registry.request("GET", "/v2/" + name + "/blobs/" + streamedDigest);
        status(served, 200);
        if (!Arrays.equals(streamed, served.body())) {
            throw new AssertionError("The served Blob differs from the committed content");
        }
    }

    @And("the Registry rejects a final chunk of {int} MiB against the declared capacity with a typed error")
    public void rejectsOversizedFinalChunk(int mebib) throws Exception {
        HttpResponse<byte[]> another = registry.request("POST", "/v2/" + name + "/blobs/uploads/");
        status(another, 202);
        oversizedLocation = header(another, "Location");
        byte[] content = pattern(mebib * 1048576);
        String oversizedDigest = digest(content);
        oversizedCommit = registry.request("PUT", oversizedLocation + "?digest=" + oversizedDigest, content,
            "Content-Type", "application/octet-stream");
        status(oversizedCommit, 413);
        String body = new String(oversizedCommit.body(), java.nio.charset.StandardCharsets.UTF_8);
        if (!body.contains("PAYLOAD_TOO_LARGE")) {
            throw new AssertionError("The oversized commit reported no typed capacity error: " + body);
        }
        attemptedDigest = oversizedDigest;
    }

    @And("the rejected commit publishes nothing, discards its Upload Session and leaves the earlier Blob served")
    public void rejectedCommitPublishesNothing() throws Exception {
        status(registry.request("GET", "/v2/" + name + "/blobs/" + attemptedDigest), 404);
        status(registry.request("GET", oversizedLocation), 404);
        status(registry.request("GET", "/v2/" + name + "/blobs/" + streamedDigest), 200);
    }

    @Given("an Upload Session for image {string} stages on disk with an idle timeout of {int} millisecond")
    public void uploadSessionWithIdleTimeout(String image, int timeoutMillis) throws Exception {
        name = image;
        registry.withProperty("registry.upload.session-idle-timeout", timeoutMillis + "ms");
        registry.start();
        started = registry.request("POST", "/v2/" + name + "/blobs/uploads/");
        status(started, 202);
        location = header(started, "Location");
        abandonedUpload = location.substring(location.lastIndexOf('/') + 1);
    }

    @When("a client abandons that Upload Session after appending a chunk and a second Upload Session is started")
    public void abandonSessionAndStartAnother() throws Exception {
        prefix = "first-";
        patched = registry.request("PATCH", location, bytes(prefix), "Content-Type", "application/octet-stream");
        status(patched, 202);
        abandonedDigest = digest(bytes(prefix));
        Thread.sleep(200L);
        status(registry.request("POST", "/v2/" + name + "/blobs/uploads/"), 202);
    }

    @Then("the Registry reclaims the staged bytes of the abandoned Upload Session")
    public void stagedBytesAreReclaimed() throws Exception {
        java.nio.file.Path staging = registry.dataDirectory().resolve("uploads");
        List<String> names = new ArrayList<>();
        if (java.nio.file.Files.isDirectory(staging)) {
            try (java.util.stream.Stream<java.nio.file.Path> entries = java.nio.file.Files.list(staging)) {
                entries.forEach(p -> names.add(p.getFileName().toString()));
            }
        }
        if (names.contains(abandonedUpload + ".staged")) {
            throw new AssertionError("The abandoned Upload Session still holds staged bytes: " + names);
        }
    }

    @Given("an Upload Session for image {string} uses an immediate idle timeout")
    public void uploadSessionWithImmediateIdleTimeout(String image) throws Exception {
        name = image;
        registry.withProperty("registry.upload.session-idle-timeout", "0ms");
        registry.start();
        started = registry.request("POST", "/v2/" + name + "/blobs/uploads/");
        status(started, 202);
        location = header(started, "Location");
        activeUploadId = location.substring(location.lastIndexOf('/') + 1);
        activeChunk = bytes("in-flight-session-content");
    }

    @When("a different Registry starts an Upload Session cleanup while a chunk body is in flight")
    public void siblingCleanupDuringActiveChunk() throws Exception {
        activeBodyRelease = new CountDownLatch(1);
        activePatch = registry.requestAsync("PATCH", location,
            heldBodyPublisher(activeChunk, activeBodyRelease),
            "Content-Type", "application/octet-stream");

        java.nio.file.Path staged = registry.dataDirectory().resolve("uploads")
            .resolve(activeUploadId + ".staged");
        if (!awaitStageLock(staged, Duration.ofSeconds(5))) {
            throw new AssertionError("The in-flight chunk did not hold the staged-file lease");
        }
        registry.startSiblingInstance();
        HttpResponse<byte[]> siblingStart = registry.requestSibling("POST",
            "/v2/" + name + "/blobs/uploads/", new byte[0]);
        status(siblingStart, 202);
        if (!java.nio.file.Files.isRegularFile(staged)) {
            throw new AssertionError("A sibling Registry reclaimed the staged file during its active write");
        }

        activeBodyRelease.countDown();
        patched = activePatch.get(10, TimeUnit.SECONDS);
    }

    @Then("the in-flight chunk completes and its Upload Session remains resumable")
    public void activeChunkSurvivesSiblingCleanup() throws Exception {
        status(patched, 202);
        HttpResponse<byte[]> offset = registry.request("GET", location);
        status(offset, 204);
        equal("0-" + (activeChunk.length - 1L), header(offset, "Range"), "active Upload Session range");
    }

    private HttpRequest.BodyPublisher heldBodyPublisher(byte[] content, CountDownLatch release) {
        return new HttpRequest.BodyPublisher() {
            @Override
            public long contentLength() {
                return -1L;
            }

            @Override
            public void subscribe(Flow.Subscriber<? super java.nio.ByteBuffer> subscriber) {
                subscriber.onSubscribe(new Flow.Subscription() {
                    private boolean emitted;
                    private volatile boolean cancelled;

                    @Override
                    public void request(long count) {
                        if (cancelled || emitted || count <= 0) {
                            return;
                        }
                        emitted = true;
                        subscriber.onNext(java.nio.ByteBuffer.wrap(content.clone()));
                        CompletableFuture.runAsync(() -> {
                            try {
                                release.await();
                                if (!cancelled) {
                                    subscriber.onComplete();
                                }
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                if (!cancelled) {
                                    subscriber.onError(interrupted);
                                }
                            }
                        });
                    }

                    @Override
                    public void cancel() {
                        cancelled = true;
                        release.countDown();
                    }
                });
            }
        };
    }

    private boolean awaitStageLock(java.nio.file.Path staged, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (java.nio.file.Files.isRegularFile(staged)) {
                try (FileChannel channel = FileChannel.open(staged,
                        StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                    try {
                        FileLock lock = channel.tryLock();
                        if (lock == null) {
                            return true;
                        }
                        lock.release();
                    } catch (OverlappingFileLockException active) {
                        return true;
                    }
                } catch (java.nio.file.NoSuchFileException absent) {
                    // The HTTP request has not yet created its staging file.
                }
            }
            Thread.sleep(5L);
        }
        return false;
    }

    @And("the abandoned Upload Session is unavailable to GET PATCH PUT and DELETE while its content stays unpublished")
    public void abandonedSessionUnavailable() throws Exception {
        status(registry.request("GET", location), 404);
        status(registry.request("PATCH", location, bytes("x-"), "Content-Type", "application/octet-stream"), 404);
        status(registry.request("PUT", location + "?digest=" + abandonedDigest, new byte[0],
            "Content-Type", "application/octet-stream"), 404);
        status(registry.request("DELETE", location), 404);
        status(registry.request("GET", "/v2/" + name + "/blobs/" + abandonedDigest), 404);
    }

    private long stagedOffset;
    private byte[] chunked;

    @Given("an Upload Session for image {string} accepts a streamed chunk under a lowered in-memory limit with a declared capacity of {int} MiB")
    public void uploadSessionForStreamedChunk(String image, int capacityMebib) throws Exception {
        name = image;
        registry.withProperty("spring.codec.max-in-memory-size", "1MB");
        registry.withProperty("registry.upload.max-size", String.valueOf(capacityMebib * 1048576L));
        registry.start();
        started = registry.request("POST", "/v2/" + name + "/blobs/uploads/");
        status(started, 202);
        location = header(started, "Location");
    }

    @When("a client appends a chunk of {int} MiB at the acknowledged offset")
    public void appendMebibChunk(int mebib) throws Exception {
        chunked = pattern(mebib * 1048576);
        String span = stagedOffset + "-" + (stagedOffset + chunked.length - 1L);
        patched = registry.request("PATCH", location, chunked,
            "Content-Type", "application/octet-stream", "Content-Range", span);
    }

    @Then("the Registry accepts the streamed chunk and reports the accumulated range")
    public void acceptedStreamedChunk() {
        status(patched, 202);
        stagedOffset += chunked.length;
        equal("0-" + (stagedOffset - 1L), header(patched, "Range"), "accumulated chunk range");
        streamed = chunked;
    }

    @When("the client commits the staged content with its SHA-256 Digest")
    public void commitStagedContent() throws Exception {
        streamedDigest = digest(streamed);
        committed = registry.request("PUT", location + "?digest=" + streamedDigest, new byte[0],
            "Content-Type", "application/octet-stream");
    }

    @And("the Registry rejects a chunk of {int} MiB at the acknowledged offset against the declared capacity with a typed error")
    public void rejectsOversizedChunk(int mebib) throws Exception {
        HttpResponse<byte[]> another = registry.request("POST", "/v2/" + name + "/blobs/uploads/");
        status(another, 202);
        oversizedLocation = header(another, "Location");
        byte[] content = pattern(mebib * 1048576);
        attemptedDigest = digest(content);
        HttpResponse<byte[]> oversize = registry.request("PATCH", oversizedLocation, content,
            "Content-Type", "application/octet-stream", "Content-Range", "0-" + (content.length - 1L));
        status(oversize, 413);
        String body = new String(oversize.body(), java.nio.charset.StandardCharsets.UTF_8);
        if (!body.contains("PAYLOAD_TOO_LARGE")) {
            throw new AssertionError("The oversized chunk reported no typed capacity error: " + body);
        }
    }

    @And("the rejected chunk publishes nothing and discards its Upload Session")
    public void rejectedChunkPublishesNothing() throws Exception {
        status(registry.request("GET", "/v2/" + name + "/blobs/" + attemptedDigest), 404);
        status(registry.request("GET", oversizedLocation), 404);
        status(registry.request("GET", "/v2/" + name + "/blobs/" + streamedDigest), 200);
    }

    /**
     * Deterministic content of an arbitrary size, so a committed MiB-scale body can
     * be compared byte for byte without a random fixture.
     */
    private byte[] pattern(int size) {
        byte[] content = new byte[size];
        for (int i = 0; i < size; i++) {
            content[i] = (byte) (i % 251);
        }
        return content;
    }

    @When("the client commits final chunk {string} with the SHA-256 Digest of {string}")
    public void commit(String last, String content) throws Exception {
        digest = digest(bytes(content));
        committed = registry.request("PUT", location + "?digest=" + digest,
            bytes(last), "Content-Type", "application/octet-stream");
    }

    @When("the client commits final chunk {string} with Content-Range {string} and the SHA-256 Digest of {string}")
    public void commitRange(String last, String range, String content) throws Exception {
        digest = digest(bytes(content));
        committed = registry.request("PUT", location + "?digest=" + digest,
            bytes(last), "Content-Type", "application/octet-stream", "Content-Range", range);
    }

    @Then("the Registry rejects the final range without publishing or consuming the Upload Session")
    public void rejectedFinalRange() throws Exception {
        assertRejectedRange(committed);
        assertRangeContinuation(committed);
        status(registry.request("GET", "/v2/" + name + "/blobs/" + digest), 404);
    }

    @Then("the Registry publishes Blob content {string} with its computed Digest")
    public void published(String content) throws Exception {
        status(committed, 201);
        equal(digest, header(committed, "Docker-Content-Digest"), "committed digest");
        HttpResponse<byte[]> read = registry.request("GET", "/v2/" + name + "/blobs/" + digest);
        status(read, 200);
        if (!Arrays.equals(bytes(content), read.body())) {
            throw new AssertionError("Committed Blob does not contain every chunk in order");
        }
        equal(digest, header(read, "Docker-Content-Digest"), "downloaded digest");
    }

    @Then("the upload responses identify the session, accepted byte range and published Blob Location")
    public void uploadHeaders() throws Exception {
        String id = location.substring(location.lastIndexOf('/') + 1);
        equal(id, header(started, "Docker-Upload-UUID"), "started session id");
        equal(id, header(patched, "Docker-Upload-UUID"), "patched session id");
        equal("0-" + (bytes(prefix).length - 1), header(patched, "Range"), "inclusive upload range");
        equal(location, header(patched, "Location"), "continuation Location");
        equal("/v2/" + name + "/blobs/" + digest, header(committed, "Location"), "published Location");
        status(registry.request("GET", header(committed, "Location")), 200);
    }

    @When("a client attempts {word} on that Upload Session through image {string}")
    public void attemptThroughOtherImage(String method, String image) throws Exception {
        attemptThroughOtherImage(method, image, "Content-Type", "application/octet-stream");
    }

    @When("a client attempts {word} with an invalid Content-Range through image {string}")
    public void invalidRangeThroughOtherImage(String method, String image) throws Exception {
        attemptThroughOtherImage(method, image, "Content-Type", "application/octet-stream",
            "Content-Range", "not-a-range");
    }

    private void attemptThroughOtherImage(String method, String image, String... headers) throws Exception {
        otherImage = image;
        attemptedDigest = digest(bytes(prefix + "intruder"));
        String id = location.substring(location.lastIndexOf('/') + 1);
        String path = "/v2/" + image + "/blobs/uploads/" + id;
        if (method.equals("PUT")) {
            path += "?digest=" + attemptedDigest;
        }
        byte[] body = method.equals("PATCH") || method.equals("PUT") ? bytes("intruder") : new byte[0];
        rejected = registry.request(method, path, body, headers);
    }

    @Then("the rejected upload response discloses no session position or continuation")
    public void noSessionDisclosure() {
        for (String name : List.of("Range", "Location", "Docker-Upload-UUID")) {
            if (rejected.headers().firstValue(name).isPresent()) {
                throw new AssertionError("Out-of-scope request disclosed " + name);
            }
        }
    }

    @Then("the Registry rejects the request as an unknown Upload Session without publishing a Blob")
    public void rejectedUnknownUpload() throws Exception {
        status(rejected, 404);
        equal("BLOB_UPLOAD_UNKNOWN", new ObjectMapper().readTree(rejected.body())
            .path("errors").path(0).path("code").asText(), "upload error code");
        status(registry.request("GET", "/v2/" + otherImage + "/blobs/" + attemptedDigest), 404);
        status(registry.request("GET", "/v2/" + name + "/blobs/" + attemptedDigest), 404);
    }

    @Then("the Registry rejects the mismatched Digest without publishing the Blob")
    public void rejectedMismatch() throws Exception {
        status(committed, 400);
        equal("DIGEST_INVALID", new ObjectMapper().readTree(committed.body())
            .path("errors").path(0).path("code").asText(), "digest error code");
        status(registry.request("GET", "/v2/" + name + "/blobs/" + digest), 404);
        String corruptDigest = digest(bytes(prefix + "corrupt"));
        status(registry.request("GET", "/v2/" + name + "/blobs/" + corruptDigest), 404);
    }

    @Then("the original image can still commit exactly {string}")
    public void originalSessionIntact(String content) throws Exception {
        commit(content.substring(prefix.length()), content);
        published(content);
    }

    @When("the client inspects that Upload Session")
    public void inspectSession() throws Exception {
        inspection = registry.request("GET", location);
    }

    @Then("the Registry reports the accepted byte range and session identity")
    public void inspectedSession() {
        status(inspection, 204);
        equal("0-" + (bytes(prefix).length - 1), header(inspection, "Range"), "accepted range");
        equal(header(started, "Docker-Upload-UUID"), header(inspection, "Docker-Upload-UUID"), "session id");
        equal(location, header(inspection, "Location"), "session Location");
        equal(0, inspection.body().length, "status response body length");
    }

    @When("the client cancels that Upload Session")
    public void cancelSession() throws Exception {
        status(registry.request("DELETE", location), 204);
    }

    @Then("the Upload Session is unavailable to GET PATCH PUT and DELETE and no Blob was published")
    public void cancelledSession() throws Exception {
        for (String method : new String[]{"GET", "PATCH", "PUT", "DELETE"}) {
            String path = method.equals("PUT") ? location + "?digest=" + digest(bytes(prefix)) : location;
            HttpResponse<byte[]> response = registry.request(method, path,
                method.equals("PATCH") ? bytes("extra") : new byte[0], "Content-Type", "application/octet-stream");
            status(response, 404);
            equal("BLOB_UPLOAD_UNKNOWN", new ObjectMapper().readTree(response.body())
                .path("errors").path(0).path("code").asText(), "cancelled session error");
        }
        status(registry.request("GET", "/v2/" + name + "/blobs/" + digest(bytes(prefix))), 404);
    }

    @When("two clients concurrently commit different final chunks to that Upload Session")
    public void concurrentCommits() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<byte[]>>> tasks = new ArrayList<>();
            for (String suffix : List.of("a", "b")) {
                String candidateDigest = digest(bytes(prefix + suffix));
                tasks.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Concurrent request start timed out");
                    }
                    return registry.request("PUT", location + "?digest=" + candidateDigest,
                        bytes(suffix), "Content-Type", "application/octet-stream");
                }));
            }
            if (!ready.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Concurrent clients did not become ready");
            }
            start.countDown();
            for (var task : tasks) {
                concurrentCommits.add(task.get(15, TimeUnit.SECONDS));
            }
        }
    }

    @Then("exactly one Blob is published and the consumed Upload Session cannot be reused")
    public void singleCommitWinner() throws Exception {
        equal(1L, concurrentCommits.stream().filter(response -> response.statusCode() == 201).count(),
            "successful concurrent commits");
        for (int index = 0; index < concurrentCommits.size(); index++) {
            HttpResponse<byte[]> response = concurrentCommits.get(index);
            byte[] content = bytes(prefix + (index == 0 ? "a" : "b"));
            String candidateDigest = digest(content);
            HttpResponse<byte[]> read = registry.request("GET", "/v2/" + name + "/blobs/" + candidateDigest);
            if (response.statusCode() == 201) {
                status(read, 200);
                equal(candidateDigest, header(response, "Docker-Content-Digest"), "winning digest");
                if (!Arrays.equals(content, read.body())) {
                    throw new AssertionError("Winning Blob contains mixed commit bodies");
                }
            } else {
                if (response.statusCode() != 404 && response.statusCode() != 409) {
                    throw new AssertionError("Unexpected losing commit status " + response.statusCode());
                }
                equal(response.statusCode() == 404 ? "BLOB_UPLOAD_UNKNOWN" : "BLOB_UPLOAD_INVALID",
                    new ObjectMapper().readTree(response.body()).path("errors").path(0).path("code").asText(),
                    "losing commit error");
                status(read, 404);
            }
        }
        status(registry.request("GET", location), 404);
        status(registry.request("PATCH", location, bytes("late"), "Content-Type", "application/octet-stream"), 404);
    }

    @When("a client appends chunk {string} with Content-Range {string}")
    public void rangedChunk(String chunk, String range) throws Exception {
        patched = registry.request("PATCH", location, bytes(chunk),
            "Content-Type", "application/octet-stream", "Content-Range", range);
    }

    @Then("the Registry rejects the range and reports the unchanged accepted offset")
    public void rejectedRange() throws Exception {
        assertRejectedRange(patched);
    }

    private void assertRejectedRange(HttpResponse<byte[]> response) throws Exception {
        status(response, 416);
        equal("0-" + (bytes(prefix).length - 1), header(response, "Range"), "unchanged range");
        equal("BLOB_UPLOAD_INVALID", new ObjectMapper().readTree(response.body())
            .path("errors").path(0).path("code").asText(), "range error");
        inspectSession();
        inspectedSession();
    }

    @Then("the rejected upload response identifies the original session and continuation Location")
    public void rejectedRangeContinuation() {
        assertRangeContinuation(patched);
    }

    private void assertRangeContinuation(HttpResponse<byte[]> response) {
        equal(header(started, "Docker-Upload-UUID"), header(response, "Docker-Upload-UUID"), "rejected session id");
        equal(location, header(response, "Location"), "rejected upload continuation");
    }

    @Then("the Registry accepts the range ending at byte {int}")
    public void acceptedRange(int end) {
        status(patched, 202);
        equal("0-" + end, header(patched, "Range"), "accepted chunk range");
    }

    @After
    public void cleanup() throws Exception {
        try {
            if (activeBodyRelease != null) {
                activeBodyRelease.countDown();
            }
        } finally {
            registry.close();
        }
    }
}
