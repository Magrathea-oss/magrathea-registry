package dev.magrathea.registry.acceptance;

import dev.magrathea.registry.application.DuplicateMountException;
import dev.magrathea.registry.application.RepositoryRegistry;
import dev.magrathea.registry.bootstrap.MagratheaRegistryApplication;
import io.cucumber.datatable.DataTable;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.web.reactive.context.ReactiveWebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Real WebFlux bootstrap acceptance for the duplicate-name facet of REQ-PRO-002. */
public class RepositoryStartupSteps {

    private Path fixtureDirectory;
    private Path profilesDirectory;
    private final Set<String> expectedDocuments = new HashSet<>();
    private ConfigurableApplicationContext context;
    private RuntimeException startupFailure;
    private boolean registryPublished;
    private int serverPort;

    @Given("the Registry is configured with these bundled Concrete Profile documents:")
    public void configuredWithBundledConcreteProfiles(DataTable table) throws IOException {
        Path target = Path.of("target").toAbsolutePath();
        Files.createDirectories(target);
        fixtureDirectory = Files.createTempDirectory(target, "registry-startup-");
        profilesDirectory = Files.createDirectory(fixtureDirectory.resolve("profiles"));
        try (InputStream parent = getClass().getResourceAsStream("/profiles/maven-hosted.yaml")) {
            if (parent == null) {
                throw new AssertionError("The bundled abstract parent maven-hosted is missing");
            }
            Files.copy(parent, profilesDirectory.resolve("maven-hosted.yaml"));
        }
        expectedDocuments.add("maven-hosted.yaml");
        Yaml yaml = new Yaml();
        for (Map<String, String> row : table.asMaps()) {
            String document = row.get("Document");
            Path file = profilesDirectory.resolve(document).normalize();
            if (!profilesDirectory.equals(file.getParent()) || !document.endsWith(".yaml")
                    || !expectedDocuments.add(document)) {
                throw new IllegalArgumentException("Invalid fixture document: " + document);
            }
            Files.writeString(file, yaml.dump(Map.of(
                "id", row.get("Repository name"),
                "kind", "concrete",
                "repository-kind", row.get("Kind"),
                "native-path", row.get("Native Path"),
                "inherits", List.of("maven-hosted"))));
        }
    }

    @When("an operator starts the Registry")
    public void operatorStartsRegistry() throws IOException {
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        ClassLoader loader = new ProfileResources(original, profilesDirectory);
        verifyFixtureResources(loader);
        SpringApplication application = new SpringApplication(MagratheaRegistryApplication.class);
        application.setWebApplicationType(WebApplicationType.REACTIVE);
        application.setRegisterShutdownHook(false);
        application.addInitializers(applicationContext -> {
            context = applicationContext;
            // Observe real publication without replacing any production bean or its behavior.
            context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof RepositoryRegistry) {
                        registryPublished = true;
                    }
                    return bean;
                }
            });
        });
        application.addListeners((ApplicationListener<ReactiveWebServerInitializedEvent>) event ->
            serverPort = event.getWebServer().getPort());
        try {
            Thread.currentThread().setContextClassLoader(loader);
            application.run("--server.address=127.0.0.1", "--server.port=0",
                "--registry.data-dir=" + fixtureDirectory.resolve("data"),
                "--spring.main.banner-mode=off");
        } catch (RuntimeException failure) {
            startupFailure = failure;
        } finally {
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    @Then("Registry startup fails with a diagnostic identifying duplicate Repository name {string}")
    public void startupFailsWithDuplicateDiagnostic(String name) {
        if (startupFailure == null) {
            throw new AssertionError("Real WebFlux startup accepted duplicate Repository name '" + name
                + "'; registry published=" + registryPublished + ", HTTP port=" + serverPort);
        }
        for (Throwable cause = startupFailure; cause != null; cause = cause.getCause()) {
            if (cause instanceof DuplicateMountException duplicate
                    && name.equals(duplicate.duplicateId()) && duplicate.getMessage().contains(name)) {
                return;
            }
        }
        throw new AssertionError("Startup did not report the typed duplicate-name rejection for '"
            + name + "'", startupFailure);
    }

    @Then("no Repositories from the rejected configuration are available")
    public void noRepositoriesAvailable() {
        if (context == null || startupFailure == null) {
            throw new AssertionError("No failed application context was observed");
        }
        // Check before @After closes anything; remember publication even if Spring rolled it back.
        if (registryPublished || context.isActive() || serverPort != 0
                || context.getBeanFactory().containsSingleton("repositoryRegistry")) {
            throw new AssertionError("The rejected configuration exposed a Registry or HTTP listener");
        }
    }

    @After
    public void cleanup() throws IOException {
        try {
            if (context != null) {
                context.close();
            }
        } finally {
            if (fixtureDirectory != null) {
                try (var paths = Files.walk(fixtureDirectory)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                }
            }
        }
    }

    private void verifyFixtureResources(ClassLoader loader) throws IOException {
        Resource[] resources = new PathMatchingResourcePatternResolver(loader)
            .getResources("classpath:/profiles/*.yaml");
        Set<String> resolved = new HashSet<>();
        for (Resource resource : resources) {
            if (!profilesDirectory.toRealPath().equals(resource.getFile().toPath().toRealPath().getParent())) {
                throw new AssertionError("Bootstrap fixture leaked a production resource: " + resource);
            }
            resolved.add(resource.getFilename());
        }
        if (resources.length != expectedDocuments.size() || !resolved.equals(expectedDocuments)) {
            throw new AssertionError("Wrong bundled fixture resources: " + resolved);
        }
    }

    /** Replace only profile resources; all classes and other resources use the original loader. */
    private static final class ProfileResources extends ClassLoader {
        private final Path directory;

        private ProfileResources(ClassLoader parent, Path directory) {
            super(parent);
            this.directory = directory;
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            if (name.equals("profiles") || name.equals("profiles/")) {
                return Collections.enumeration(List.of(directory.toUri().toURL()));
            }
            return super.getResources(name);
        }

        @Override
        public URL getResource(String name) {
            if (!name.startsWith("profiles/")) {
                return super.getResource(name);
            }
            // classpath: resolves this directory via singular getResource, then scans its files.
            Path path = directory.resolve(name.substring("profiles/".length())).normalize();
            if (!path.startsWith(directory) || !Files.exists(path)) {
                return null;
            }
            try {
                return path.toUri().toURL();
            } catch (MalformedURLException failure) {
                throw new IllegalStateException("Invalid fixture resource: " + path, failure);
            }
        }
    }
}
