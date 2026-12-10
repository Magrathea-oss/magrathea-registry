package dev.magrathea.registry.acceptance;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import reactor.core.publisher.Hooks;

import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.*;

/** Manifest documents are exercised over HTTP with real CAS and reference persistence. */
public class RegistryV2ManifestSteps {
    private static final String OCI_MANIFEST = "application/vnd.oci.image.manifest.v1+json";
    private static final String OCI_INDEX = "application/vnd.oci.image.index.v1+json";
    private final RegistryV2HttpFixture registry = new RegistryV2HttpFixture();
    private String name;
    private byte[] manifest;
    private String manifestDigest;
    private String configDigest;
    private int configLength;
    private String ref;
    private HttpResponse<byte[]> publication;
    private final List<HttpResponse<byte[]>> reads = new ArrayList<>();
    private HttpResponse<byte[]> negotiatedGet;
    private HttpResponse<byte[]> negotiatedHead;
    private HttpResponse<byte[]> tagList;
    private final List<HttpResponse<byte[]>> tagPages = new ArrayList<>();
    private HttpResponse<byte[]> removal;
    private HttpResponse<byte[]> digestRemoval;
    private String removedTag;
    private String remainingTag;
    private byte[] previousManifest;
    private byte[] indexManifest;
    private String childDigest;
    private String previousDigest;
    private HttpResponse<byte[]> stalePublication;
    private String staleDigest;
    private final List<HttpResponse<byte[]>> concurrentUpdates = new ArrayList<>();
    private final List<byte[]> candidates = new ArrayList<>();
    private final List<Throwable> droppedErrors = new CopyOnWriteArrayList<>();
    private boolean observingDroppedErrors;

    @Given("Registry V2 image {string} is ready for Manifest validation")
    public void registryV2ImageReady(String image) throws Exception {
        registry.start();
        name = image;
    }

    @Given("an OCI Manifest with a stored config Blob for image {string}")
    public void manifestWithConfig(String image) throws Exception {
        registry.start();
        name = image;
        byte[] config = bytes("{\"architecture\":\"amd64\",\"os\":\"linux\",\"config\":{},"
            + "\"rootfs\":{\"type\":\"layers\",\"diff_ids\":[]}}");
        configDigest = registry.publishBlob(name, config);
        configLength = config.length;
        manifest = bytes("{\"schemaVersion\":2,\"mediaType\":\"" + OCI_MANIFEST + "\","
            + "\"config\":{\"mediaType\":\"application/vnd.oci.image.config.v1+json\","
            + "\"digest\":\"" + configDigest + "\",\"size\":" + configLength + "},\"layers\":[]}");
        manifestDigest = digest(manifest);
    }

    @Given("an OCI Manifest with a stored config Blob and a stored layer Blob for image {string}")
    public void manifestWithConfigAndLayer(String image) throws Exception {
        manifestWithConfig(image);
        byte[] layer = bytes("registry-v2-layer-content");
        String layerDigest = registry.publishBlob(name, layer);
        manifest = bytes("{\"schemaVersion\":2,\"mediaType\":\"" + OCI_MANIFEST + "\","
            + "\"config\":{\"mediaType\":\"application/vnd.oci.image.config.v1+json\","
            + "\"digest\":\"" + configDigest + "\",\"size\":" + configLength + "},\"layers\":["
            + "{\"mediaType\":\"application/vnd.oci.image.layer.v1.tar+gzip\","
            + "\"digest\":\"" + layerDigest + "\",\"size\":" + layer.length + "}]}");
        manifestDigest = digest(manifest);
    }

    @Given("a Manifest document bound of {int} MiB for image {string}")
    public void manifestDocumentBound(int mebib, String image) throws Exception {
        droppedErrors.clear();
        Hooks.onErrorDropped(droppedErrors::add);
        observingDroppedErrors = true;
        registry.withProperty("registry.manifest.max-size", String.valueOf(mebib * 1048576L));
        registry.start();
        name = image;
        byte[] config = bytes("{\"architecture\":\"amd64\",\"os\":\"linux\",\"config\":{},"
            + "\"rootfs\":{\"type\":\"layers\",\"diff_ids\":[]}}");
        configDigest = registry.publishBlob(name, config);
        configLength = config.length;
        ref = "latest";
    }

    /**
     * A well-formed OCI Manifest of an exact document size: the padding lives in an
     * annotation, so the document stays valid for the Registry's own descriptor
     * validation and only its size crosses the declared bound.
     */
    private byte[] documentOf(int totalBytes) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        com.fasterxml.jackson.databind.node.ObjectNode document = mapper.createObjectNode();
        document.put("schemaVersion", 2);
        document.put("mediaType", OCI_MANIFEST);
        com.fasterxml.jackson.databind.node.ObjectNode config = document.putObject("config");
        config.put("mediaType", "application/vnd.oci.image.config.v1+json");
        config.put("digest", configDigest);
        config.put("size", configLength);
        document.putArray("layers");
        String base = mapper.writeValueAsString(document);
        String shell = base.substring(0, base.length() - 1) + ",\"annotations\":{\"padding\":\"";
        String padding = "x".repeat(Math.max(0, totalBytes - shell.length() - 3));
        return bytes(shell + padding + "\"}}");
    }

    @When("a client publishes an oversized Manifest through the hosted Native Path route")
    public void publishOversizedManifestThroughHostedPath() throws Exception {
        manifest = documentOf(2 * 1048576);
        manifestDigest = digest(manifest);
        publication = registry.request("PUT",
            "/repository/docker-releases/real-image/manifests/latest", manifest,
            "Content-Type", OCI_MANIFEST);
    }

    @Then("generic hosted publication may store it but Registry V2 rejects oversized GET and HEAD with typed 413")
    public void rejectOversizedManifestReads() throws Exception {
        status(publication, 201);
        HttpResponse<byte[]> get = registry.request("GET", manifestPath("latest"));
        status(get, 413);
        equal("PAYLOAD_TOO_LARGE", new ObjectMapper().readTree(get.body()).path("error").asText(),
            "oversized stored Manifest GET error");
        status(registry.request("HEAD", manifestPath("latest")), 413);
    }

    @When("a client publishes malformed Manifest shape {word} at ref {string}")
    public void publishMalformedManifest(String shape, String reference) throws Exception {
        String body = switch (shape) {
            case "empty" -> "";
            case "missing-schema" -> "{\"mediaType\":\"" + OCI_MANIFEST
                + "\",\"config\":{\"digest\":\"sha256:" + "0".repeat(64)
                + "\",\"size\":0},\"layers\":[]}";
            case "missing-descriptors" -> "{\"schemaVersion\":2,\"mediaType\":\"" + OCI_MANIFEST + "\"}";
            case "non-text-digest" -> "{\"schemaVersion\":2,\"mediaType\":\"" + OCI_MANIFEST
                + "\",\"config\":{\"mediaType\":\"application/vnd.oci.image.config.v1+json\","
                + "\"digest\":7,\"size\":0},\"layers\":[]}";
            case "non-array-layers" -> "{\"schemaVersion\":2,\"mediaType\":\"" + OCI_MANIFEST
                + "\",\"config\":{\"mediaType\":\"application/vnd.oci.image.config.v1+json\","
                + "\"digest\":\"sha256:" + "0".repeat(64) + "\",\"size\":0},\"layers\":{}}";
            case "overflow-schema-version" -> "{\"schemaVersion\":4294967298,\"mediaType\":\""
                + OCI_INDEX + "\",\"manifests\":[]}";
            case "trailing-json" -> "{\"schemaVersion\":2,\"mediaType\":\"" + OCI_INDEX
                + "\",\"manifests\":[]} trailing";
            default -> throw new AssertionError("Unsupported malformed Manifest shape " + shape);
        };
        manifest = bytes(body);
        manifestDigest = digest(manifest);
        ref = reference;
        publication = registry.request("PUT", manifestPath(ref), manifest, "Content-Type", OCI_MANIFEST);
    }

    @When("a client publishes a valid padded Manifest document of {int} MiB")
    public void publishPaddedDocument(int mebib) throws Exception {
        manifest = documentOf(mebib * 1048576);
        manifestDigest = digest(manifest);
        publication = registry.request("PUT", manifestPath(ref), manifest,
            "Content-Type", OCI_MANIFEST);
    }

    @Then("the Registry rejects the Manifest document with a typed bound error")
    public void rejectedByDocumentBound() throws Exception {
        status(publication, 413);
        String body = new String(publication.body(), java.nio.charset.StandardCharsets.UTF_8);
        equal("PAYLOAD_TOO_LARGE", new ObjectMapper().readTree(body).path("error").asText(),
            "rejection error code");
        if (body.contains("requestId")) {
            throw new AssertionError("The rejection is a framework error document: " + body);
        }
    }

    /**
     * The Registry reports the byte count at which the arriving document crossed the
     * declared bound, which is what distinguishes a bound enforced while the body
     * arrives from a whole-body read that is rejected afterwards. A Registry that read
     * the request through would report a crossing size close to the body it was sent,
     * and with it the heap it held for a document this route must materialize in order
     * to digest and validate.
     */
    @Then("the rejection reports the crossing byte count at the declared bound rather than the whole body")
    public void rejectionReportsTheCrossingSize() throws Exception {
        String body = new String(publication.body(), java.nio.charset.StandardCharsets.UTF_8);
        java.util.regex.Matcher reported = java.util.regex.Pattern
            .compile("manifest document of (\\d+) bytes exceeds the declared manifest "
                + "document bound of (\\d+) bytes").matcher(body);
        if (!reported.find()) {
            throw new AssertionError("The rejection does not report where the body crossed the "
                + "declared bound: " + body);
        }
        long bound = Long.parseLong(reported.group(2));
        long crossing = Long.parseLong(reported.group(1));
        if (bound != 1048576L) {
            throw new AssertionError("The Registry reported a declared bound of " + bound
                + " instead of the configured 1 MiB");
        }
        if (crossing <= bound) {
            throw new AssertionError("The reported crossing size does not exceed the bound it "
                + "crossed: " + crossing);
        }
        if (crossing > bound + 3 * 1048576L) {
            throw new AssertionError("The Registry held " + crossing + " bytes of a document whose "
                + "declared bound is " + bound + ", so the bound was not enforced while the body "
                + "arrived");
        }
    }

    @Then("the rejected Manifest publishes no reference and stores no content")
    public void rejectedDocumentPublishesNothing() throws Exception {
        status(registry.request("GET", manifestPath(ref), new byte[0], "Accept", OCI_MANIFEST), 404);
        status(registry.request("GET", "/v2/" + name + "/blobs/" + manifestDigest), 404);
    }

    @Then("cancelling the rejected Manifest request does not double-release a pooled body buffer")
    public void rejectedDocumentDoesNotDoubleReleasePooledBuffers() throws Exception {
        TimeUnit.MILLISECONDS.sleep(100);
        if (!droppedErrors.isEmpty()) {
            throw new AssertionError("Manifest request cancellation dropped reactive errors: "
                + droppedErrors.stream()
                    .map(error -> error.getClass().getSimpleName() + ": " + error.getMessage())
                    .toList());
        }
    }

    @Then("the Registry publishes the Manifest document and serves it")
    public void publishesAndServesDocument() throws Exception {
        status(publication, 201);
        HttpResponse<byte[]> served = registry.request("GET", manifestPath(ref), new byte[0],
            "Accept", OCI_MANIFEST);
        status(served, 200);
        if (!Arrays.equals(manifest, served.body())) {
            throw new AssertionError("The served Manifest differs from the published document");
        }
    }

    @When("a client publishes that Manifest with {word} referencing an unpublished Blob")
    public void publishWithUnpublishedReference(String descriptor) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var document = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(manifest);
        String unpublished = digest(bytes("unpublished-" + descriptor + "-blob"));
        if (descriptor.equals("config")) {
            document.putObject("config").put("mediaType", "application/vnd.oci.image.config.v1+json")
                .put("digest", unpublished).put("size", 1);
        } else if (descriptor.equals("layer")) {
            document.putArray("layers").addObject()
                .put("mediaType", "application/vnd.oci.image.layer.v1.tar+gzip")
                .put("digest", unpublished).put("size", 1);
        } else {
            throw new AssertionError("Unsupported descriptor " + descriptor);
        }
        manifest = mapper.writeValueAsBytes(document);
        manifestDigest = digest(manifest);
        ref = "latest";
        publication = registry.request("PUT", manifestPath(ref), manifest, "Content-Type", OCI_MANIFEST);
    }

    @Then("the Registry rejects the Manifest as invalid without publishing any reference")
    public void rejectedInvalidManifest() throws Exception {
        status(publication, 400);
        equal("MANIFEST_INVALID", new ObjectMapper().readTree(publication.body())
            .path("errors").path(0).path("code").asText(), "invalid Manifest error");
        for (String reference : List.of(ref, manifestDigest)) {
            status(registry.request("GET", manifestPath(reference)), 404);
            status(registry.request("HEAD", manifestPath(reference)), 404);
        }
    }

    @When("a client publishes that Manifest at ref {string}")
    public void publish(String reference) throws Exception {
        ref = reference;
        publication = registry.request("PUT", manifestPath(ref), manifest, "Content-Type", OCI_MANIFEST);
    }

    @Then("the Registry publishes the exact Manifest by Tag and computed Digest")
    public void publishedManifest() throws Exception {
        status(publication, 201);
        for (String reference : new String[]{ref, manifestDigest}) {
            HttpResponse<byte[]> response = registry.request("GET", manifestPath(reference),
                new byte[0], "Accept", OCI_MANIFEST);
            status(response, 200);
            if (!Arrays.equals(manifest, response.body())) {
                throw new AssertionError("Manifest bytes changed at ref " + reference);
            }
            equal(manifestDigest, header(response, "Docker-Content-Digest"), "Manifest digest");
        }
    }

    @Then("the Manifest publication returns its computed Digest and canonical Location")
    public void publicationHeaders() {
        equal(manifestDigest, header(publication, "Docker-Content-Digest"), "publication digest");
        equal(manifestPath(manifestDigest), header(publication, "Location"), "Manifest Location");
    }

    @Given("a published OCI Manifest at tag {string} for image {string}")
    public void storedManifest(String tag, String image) throws Exception {
        manifestWithConfig(image);
        publish(tag);
        status(publication, 201);
    }

    @When("a client reads that Manifest by Tag and Digest without an Accept preference")
    public void readBothRefs() throws Exception {
        for (String reference : List.of(ref, manifestDigest)) {
            reads.add(registry.request("GET", manifestPath(reference)));
        }
    }

    @Then("GET and HEAD return the stored Manifest representation with consistent metadata")
    public void manifestReadMetadata() throws Exception {
        equal(2, reads.size(), "Tag and Digest reads");
        for (HttpResponse<byte[]> response : reads) {
            status(response, 200);
            if (!Arrays.equals(manifest, response.body())) {
                throw new AssertionError("Manifest representation bytes changed");
            }
            equal(OCI_MANIFEST, header(response, "Content-Type"), "stored Manifest media type");
            equal(manifestDigest, header(response, "Docker-Content-Digest"), "Manifest digest");
            equal(Integer.toString(manifest.length), header(response, "Content-Length"), "Manifest length");
            HttpResponse<byte[]> head = registry.request("HEAD", response.uri().getRawPath());
            status(head, 200);
            for (String field : List.of("Content-Type", "Content-Length", "Docker-Content-Digest")) {
                equal(header(response, field), header(head, field), "HEAD " + field);
            }
            equal(0, head.body().length, "HEAD body length");
        }
    }

    @Then("GET and HEAD reject absent Manifest refs and other Repository or image scopes")
    public void absentManifestRefs() throws Exception {
        for (String path : List.of(manifestPath("missing"),
                "/v2/oci-releases/real-image/manifests/" + manifestDigest,
                "/v2/docker-releases/other-image/manifests/" + manifestDigest)) {
            for (String method : List.of("GET", "HEAD")) {
                status(registry.request(method, path), 404);
            }
        }
    }

    @When("the client requests that Manifest with Accept {string}")
    public void negotiate(String accept) throws Exception {
        negotiatedGet = registry.request("GET", manifestPath(ref), new byte[0], "Accept", accept);
        negotiatedHead = registry.request("HEAD", manifestPath(ref), new byte[0], "Accept", accept);
    }

    @Then("GET and HEAD respond {int} without relabelling the Manifest")
    public void negotiated(int expectedStatus) {
        status(negotiatedGet, expectedStatus);
        status(negotiatedHead, expectedStatus);
        equal(0, negotiatedHead.body().length, "HEAD body length");
        if (expectedStatus == 200) {
            equal(OCI_MANIFEST, header(negotiatedGet, "Content-Type"), "stored representation type");
            for (String field : List.of("Content-Type", "Content-Length", "Docker-Content-Digest")) {
                equal(header(negotiatedGet, field), header(negotiatedHead, field), "negotiated HEAD " + field);
            }
            if (!Arrays.equals(manifest, negotiatedGet.body())) {
                throw new AssertionError("Negotiation transformed the Manifest bytes");
            }
        } else {
            equal(0, negotiatedGet.body().length, "unacceptable representation body length");
        }
    }

    @When("the Registry restarts with its existing data")
    public void restartRegistry() {
        registry.restart();
    }

    @Then("the Registry rejects the Manifest Digest and publishes neither Digest reference")
    public void rejectManifestDigest() throws Exception {
        status(publication, 400);
        equal("DIGEST_INVALID", new ObjectMapper().readTree(publication.body())
            .path("errors").path(0).path("code").asText(), "Manifest digest error");
        for (String reference : List.of(ref, manifestDigest)) {
            status(registry.request("GET", manifestPath(reference)), 404);
            status(registry.request("HEAD", manifestPath(reference)), 404);
        }
    }

    @Given("that Manifest is also published at tag {string}")
    public void publishAdditionalTag(String tag) throws Exception {
        publish(tag);
        status(publication, 201);
    }

    @When("a client lists the Tags for that image")
    public void listTags() throws Exception {
        tagList = registry.request("GET", "/v2/" + name + "/tags/list");
    }

    @Then("the Registry identifies the image and returns only Tags {string} and {string}")
    public void listedTags(String first, String second) throws Exception {
        status(tagList, 200);
        var document = new ObjectMapper().readTree(tagList.body());
        List<String> actualTags = new ArrayList<>();
        document.path("tags").forEach(tag -> actualTags.add(tag.asText()));
        equal(List.of(first, second), actualTags, "persisted, lexically ordered Tags without Digest refs");
        equal(name, document.path("name").asText(), "tag list image name");
    }

    @When("a client traverses the image Tags one per page")
    public void pageTags() throws Exception {
        HttpResponse<byte[]> first = registry.request("GET", "/v2/" + name + "/tags/list?n=1");
        tagPages.add(first);
        status(first, 200);
        String link = header(first, "Link");
        equal("</v2/" + name + "/tags/list?n=1&last=1.0.0>; rel=\"next\"", link, "continuation Link");
        tagPages.add(registry.request("GET", link.substring(1, link.indexOf('>'))));
    }

    @Then("the pages contain each Tag once with a bounded continuation and no Digest aliases")
    public void boundedTagPages() throws Exception {
        List<String> names = new ArrayList<>();
        for (HttpResponse<byte[]> response : tagPages) {
            status(response, 200);
            var page = new ObjectMapper().readTree(response.body());
            equal(name, page.path("name").asText(), "page image name");
            equal(1, page.path("tags").size(), "bounded page size");
            names.add(page.path("tags").path(0).asText());
        }
        equal(List.of("1.0.0", "latest"), names, "paged Tags");
        equal(false, tagPages.getLast().headers().firstValue("Link").isPresent(), "terminal page Link");
        status(registry.request("GET", "/v2/" + name + "/tags/list?n=0"), 400);
        status(registry.request("GET", "/v2/" + name + "/tags/list?n=1001"), 400);
    }

    @Then("another Repository or image exposes none of those Tags")
    public void isolatedTagLists() throws Exception {
        for (String image : List.of("oci-releases/real-image", "docker-releases/other-image")) {
            HttpResponse<byte[]> response = registry.request("GET", "/v2/" + image + "/tags/list");
            status(response, 200);
            var page = new ObjectMapper().readTree(response.body());
            equal(image, page.path("name").asText(), "isolated page image name");
            equal(0, page.path("tags").size(), "isolated Tags");
        }
    }

    @When("a client publishes a newer Manifest at the same Tag")
    public void updateManifest() throws Exception {
        previousManifest = manifest;
        previousDigest = manifestDigest;
        ObjectMapper mapper = new ObjectMapper();
        var document = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(manifest);
        document.putObject("annotations").put("org.opencontainers.image.version", "2");
        manifest = mapper.writeValueAsBytes(document);
        manifestDigest = digest(manifest);
        publish(ref);
    }

    @Then("the previous Digest still returns the original Manifest after Registry restart")
    public void previousDigestUnchanged() throws Exception {
        registry.restart();
        publishedManifest();
        HttpResponse<byte[]> previous = registry.request("GET", manifestPath(previousDigest));
        status(previous, 200);
        equal(previousDigest, header(previous, "Docker-Content-Digest"), "previous digest");
        if (!Arrays.equals(previousManifest, previous.body())) {
            throw new AssertionError("Updating a Tag rewrote the previous immutable Manifest");
        }
    }

    @When("a second publisher updates the Tag using a revision superseded by the first publisher")
    public void staleTagUpdate() throws Exception {
        String expectedRevision = manifestDigest;
        updateManifest();
        status(publication, 201);
        ObjectMapper mapper = new ObjectMapper();
        var stale = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(manifest);
        stale.putObject("annotations").put("org.opencontainers.image.version", "3");
        byte[] body = mapper.writeValueAsBytes(stale);
        staleDigest = digest(body);
        stalePublication = registry.request("PUT", manifestPath(ref), body,
            "Content-Type", OCI_MANIFEST, "If-Match", "\"" + expectedRevision + "\"");
    }

    @Then("the Registry rejects the stale Tag update with a conflict and preserves the current Manifest")
    public void rejectedStaleTag() throws Exception {
        status(stalePublication, 409);
        equal("MANIFEST_INVALID", new ObjectMapper().readTree(stalePublication.body())
            .path("errors").path(0).path("code").asText(), "stale revision error");
        publishedManifest();
    }

    @Then("the stale publisher's Manifest has no visible Digest reference")
    public void noStaleDigestAlias() throws Exception {
        status(registry.request("GET", manifestPath(staleDigest)), 404);
        status(registry.request("HEAD", manifestPath(staleDigest)), 404);
    }

    @When("two publishers concurrently replace that Tag using the same current revision")
    public void competingTagUpdates() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ObjectMapper mapper = new ObjectMapper();
        for (String version : List.of("candidate-a", "candidate-b")) {
            var candidate = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(manifest);
            candidate.putObject("annotations").put("org.opencontainers.image.version", version);
            candidates.add(mapper.writeValueAsBytes(candidate));
        }
        String revision = "\"" + manifestDigest + "\"";
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<byte[]>>> tasks = new ArrayList<>();
            for (byte[] body : candidates) {
                tasks.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Tag update start timed out");
                    }
                    return registry.request("PUT", manifestPath(ref), body,
                        "Content-Type", OCI_MANIFEST, "If-Match", revision);
                }));
            }
            if (!ready.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Publishers did not become ready");
            }
            start.countDown();
            for (var task : tasks) {
                concurrentUpdates.add(task.get(15, TimeUnit.SECONDS));
            }
        }
    }

    @Then("one replacement wins and the conflicting Manifest has no visible Digest alias")
    public void oneTagWinner() throws Exception {
        equal(1L, concurrentUpdates.stream().filter(response -> response.statusCode() == 201).count(), "winning updates");
        equal(1L, concurrentUpdates.stream().filter(response -> response.statusCode() == 409).count(), "conflicting updates");
        for (int index = 0; index < concurrentUpdates.size(); index++) {
            HttpResponse<byte[]> publication = concurrentUpdates.get(index);
            String candidateDigest = digest(candidates.get(index));
            HttpResponse<byte[]> read = registry.request("GET", manifestPath(candidateDigest));
            if (publication.statusCode() == 201) {
                status(read, 200);
                HttpResponse<byte[]> latest = registry.request("GET", manifestPath(ref));
                status(latest, 200);
                equal(candidateDigest, header(latest, "Docker-Content-Digest"), "winning Tag revision");
                if (!Arrays.equals(candidates.get(index), read.body()) || !Arrays.equals(read.body(), latest.body())) {
                    throw new AssertionError("Tag and Digest do not expose the same winning Manifest");
                }
            } else {
                status(read, 404);
                equal("MANIFEST_INVALID", new ObjectMapper().readTree(publication.body())
                    .path("errors").path(0).path("code").asText(), "conditional update error");
            }
        }
    }

    @When("a client republishes the identical Manifest using its current ETag")
    public void identicalPublication() throws Exception {
        HttpResponse<byte[]> current = registry.request("GET", manifestPath(ref));
        status(current, 200);
        equal("\"" + manifestDigest + "\"", header(current, "ETag"), "current revision ETag");
        publication = registry.request("PUT", manifestPath(ref), manifest,
            "Content-Type", OCI_MANIFEST, "If-Match", header(current, "ETag"));
    }

    @When("a client deletes the Manifest at tag {string}")
    public void deleteTaggedManifest(String tag) throws Exception {
        removedTag = tag;
        removal = registry.request("DELETE", manifestPath(tag));
    }

    @Then("the Registry accepts the removal and keeps the stored Manifest addressable by Digest")
    public void tagRemovalAccepted() throws Exception {
        status(removal, 202);
        equal(0, removal.body().length, "removal response body length");
        for (String method : List.of("GET", "HEAD")) {
            status(registry.request(method, manifestPath(removedTag)), 404);
        }
        HttpResponse<byte[]> digestRead = registry.request("GET", manifestPath(manifestDigest));
        status(digestRead, 200);
        equal(manifestDigest, header(digestRead, "Docker-Content-Digest"), "retained Manifest digest");
        if (!Arrays.equals(manifest, digestRead.body())) {
            throw new AssertionError("Removing a Tag changed the stored Manifest bytes");
        }
        List<String> tags = remainingTags();
        equal(1, tags.size(), "remaining Tags after removal");
        remainingTag = tags.getFirst();
    }

    @When("a client deletes the Manifest at that computed Digest")
    public void deleteDigestManifest() throws Exception {
        digestRemoval = registry.request("DELETE", manifestPath(manifestDigest));
    }

    @Then("the Registry accepts the removal of the Digest address")
    public void digestRemovalAccepted() throws Exception {
        status(digestRemoval, 202);
        equal(0, digestRemoval.body().length, "digest removal response body length");
        for (String method : List.of("GET", "HEAD")) {
            status(registry.request(method, manifestPath(manifestDigest)), 404);
        }
    }

    @Then("the removed Manifest addresses stay absent while the remaining Tag still serves the Manifest")
    public void removalsSurviveRestart() throws Exception {
        for (String method : List.of("GET", "HEAD")) {
            status(registry.request(method, manifestPath(manifestDigest)), 404);
            status(registry.request(method, manifestPath(removedTag)), 404);
        }
        equal(List.of(remainingTag), remainingTags(), "Tags after restart");
        HttpResponse<byte[]> remaining = registry.request("GET", manifestPath(remainingTag));
        status(remaining, 200);
        equal(manifestDigest, header(remaining, "Docker-Content-Digest"), "remaining Tag digest");
        if (!Arrays.equals(manifest, remaining.body())) {
            throw new AssertionError("Restart changed the remaining Manifest bytes");
        }
    }

    @Then("a repeated removal of an absent Manifest reports MANIFEST_UNKNOWN without touching another scope")
    public void absentManifestRemoval() throws Exception {
        for (String path : List.of(manifestPath(removedTag), manifestPath(manifestDigest),
                "/v2/oci-releases/real-image/manifests/" + manifestDigest,
                "/v2/docker-releases/other-image/manifests/" + manifestDigest)) {
            HttpResponse<byte[]> response = registry.request("DELETE", path);
            status(response, 404);
            equal("MANIFEST_UNKNOWN", new ObjectMapper().readTree(response.body())
                .path("errors").path(0).path("code").asText(), "absent Manifest error");
        }
    }

    @When("a client publishes an index Manifest whose child descriptor is {word} at ref {string}")
    public void publishIndexWithInvalidChild(String descriptor, String reference) throws Exception {
        ref = reference;
        childDigest = manifestDigest;
        long declaredSize = manifest.length;
        String childMediaType = OCI_MANIFEST;
        if (descriptor.equals("unpublished")) {
            childDigest = digest(bytes("unpublished-child-manifest"));
        } else if (descriptor.equals("mis-sized")) {
            declaredSize = manifest.length + 1L;
        } else if (descriptor.equals("media-type-mismatch")) {
            childMediaType = "application/vnd.docker.distribution.manifest.v2+json";
        } else if (descriptor.equals("invalid-media-type")) {
            childMediaType = "not a media type";
        } else if (!descriptor.equals("malformed")) {
            throw new AssertionError("Unsupported child descriptor " + descriptor);
        }
        indexManifest = bytes(indexDocument(descriptor.equals("malformed")
            ? "sha256:not-a-digest" : childDigest, declaredSize, childMediaType));
        manifestDigest = digest(indexManifest);
        publication = registry.request("PUT", manifestPath(ref), indexManifest, "Content-Type", OCI_INDEX);
    }

    @When("a client publishes an index Manifest referencing that Manifest's Digest at ref {string}")
    public void publishIndex(String reference) throws Exception {
        ref = reference;
        childDigest = manifestDigest;
        indexManifest = bytes(indexDocument(childDigest, manifest.length));
        manifestDigest = digest(indexManifest);
        publication = registry.request("PUT", manifestPath(ref), indexManifest, "Content-Type", OCI_INDEX);
    }

    @Then("the Registry publishes the index Manifest with its child Manifest reference")
    public void publishedIndex() throws Exception {
        status(publication, 201);
        equal(manifestDigest, header(publication, "Docker-Content-Digest"), "index Manifest digest");
        for (String address : List.of(ref, manifestDigest)) {
            HttpResponse<byte[]> read = registry.request("GET", manifestPath(address), new byte[0],
                "Accept", OCI_INDEX);
            status(read, 200);
            equal(manifestDigest, header(read, "Docker-Content-Digest"), "index Manifest digest header");
            if (!Arrays.equals(indexManifest, read.body())) {
                throw new AssertionError("Index Manifest bytes changed at " + address);
            }
        }
        HttpResponse<byte[]> child = registry.request("GET", manifestPath(childDigest), new byte[0],
            "Accept", OCI_MANIFEST);
        status(child, 200);
        equal(childDigest, header(child, "Docker-Content-Digest"), "child Manifest digest");
    }

    private String indexDocument(String childDigest, long childSize) {
        return indexDocument(childDigest, childSize, OCI_MANIFEST);
    }

    private String indexDocument(String childDigest, long childSize, String childMediaType) {
        return "{\"schemaVersion\":2,\"mediaType\":\"" + OCI_INDEX + "\",\"manifests\":["
            + "{\"mediaType\":\"" + childMediaType + "\",\"digest\":\"" + childDigest
            + "\",\"size\":" + childSize + ",\"platform\":{\"architecture\":\"amd64\",\"os\":\"linux\"}}]}";
    }

    private List<String> remainingTags() throws Exception {
        HttpResponse<byte[]> response = registry.request("GET", "/v2/" + name + "/tags/list");
        status(response, 200);
        List<String> tags = new ArrayList<>();
        new ObjectMapper().readTree(response.body()).path("tags").forEach(tag -> tags.add(tag.asText()));
        return tags;
    }

    private String manifestPath(String reference) {
        return "/v2/" + name + "/manifests/" + reference;
    }

    @After
    public void cleanup() throws Exception {
        try {
            registry.close();
        } finally {
            if (observingDroppedErrors) {
                Hooks.resetOnErrorDropped();
                observingDroppedErrors = false;
            }
        }
    }
}
