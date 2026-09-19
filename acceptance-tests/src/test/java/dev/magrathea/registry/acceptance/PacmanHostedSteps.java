package dev.magrathea.registry.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.util.Arrays;

import static dev.magrathea.registry.acceptance.RegistryV2HttpFixture.*;

/**
 * Cucumber glue for {@code features/pacman-hosted.feature} (REQ-PAC-001).
 *
 * <p>Story BDD validation drives the real application composition over real HTTP
 * through the scenario-owned fixture: the bundled concrete profiles are mounted by
 * the real startup composer, the publisher stores the repository database, its
 * detached signature and its file listing through the hosted artifact route, and the
 * client reads them back through the distribution mirror layout. No fake or
 * in-memory production state is used; every assertion checks observed behavior.</p>
 */
public class PacmanHostedSteps {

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

    @Given("Repository {string} publishes the package {string} for architecture {string}")
    public void publishesPackage(String repository, String file, String arch) throws Exception {
        repositoryId = repository;
        architecture = arch;
        publishedPackage = file;
        packageBytes = bytes("magrathea-registry-pacman-package");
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

    private void requireStarted() throws Exception {
        if (!started) {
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
        registry.close();
    }
}
