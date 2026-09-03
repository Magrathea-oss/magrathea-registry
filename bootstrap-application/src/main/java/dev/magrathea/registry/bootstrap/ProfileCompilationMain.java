package dev.magrathea.registry.bootstrap;

import dev.magrathea.registry.application.ProfileCompilationResult;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.ProfileInheritanceCycleException;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Runnable CLI main for profile compilation (REQ-PRO-001).
 *
 * <p>Composition root: loads profile YAML, parses it via the infrastructure adapter,
 * compiles the profile set via the application use case, and reports the result
 * (validated abstract vs instantiated repository) through slf4j logging. With no
 * arguments it compiles every bundled profile discovered by scanning the classpath
 * {@code /profiles/} directory (package-manager-neutral: no profile id is hard-coded);
 * with arguments it compiles the given profile files or classpath resource stems
 * (relative to {@code /profiles/}).</p>
 *
 * <p>Exit codes: {@code 0} on successful compilation; {@code 1} when a profile input
 * cannot be found or read (expected user error — logged without a stack-trace dump);
 * {@code 2} when compilation rejects the profile set (inheritance cycle) so shell
 * scripts can distinguish a missing input from a rejected profile set.</p>
 *
 * <p>The two {@code block()} calls below are the CLI runtime boundary: the process
 * entry point subscribes the reactive parser and compilation chains once per run.
 * They sit inside clearly handled paths and are never part of a reactive request
 * chain.</p>
 */
public final class ProfileCompilationMain {

    private static final Logger log = LoggerFactory.getLogger(ProfileCompilationMain.class);

    /** Exit code 0: the profile set compiled successfully. */
    private static final int EXIT_OK = 0;
    /** Exit code 1: a profile input could not be found or read (expected user error). */
    private static final int EXIT_INPUT_ERROR = 1;
    /** Exit code 2: compilation rejected the profile set (inheritance cycle). */
    private static final int EXIT_REJECTED = 2;

    public static void main(String[] args) {
        System.exit(compile(args));
    }

    private static int compile(String[] args) {
        List<String> inputs;
        try {
            inputs = args.length > 0 ? List.of(args) : bundledProfileInputs();
        } catch (IOException e) {
            log.error("Profile inputs could not be read: {}", e.getMessage());
            return EXIT_INPUT_ERROR;
        }

        ProfileYamlParser parser = new SnakeYamlProfileParser();
        ProfileCompilationService service = new ProfileCompilationService();

        List<ProfileDocument> documents = new ArrayList<>();
        for (String input : inputs) {
            try {
                String yaml = readYaml(input);
                documents.add(parser.parse(yaml).block());
            } catch (IOException e) {
                log.error("{}", e.getMessage());
                return EXIT_INPUT_ERROR;
            }
        }

        log.info("Magrathea Registry profile-compilation CLI (REQ-PRO-001)");
        log.info("Compiling {} profile(s): {}", documents.size(), inputs);

        List<ProfileCompilationResult> results;
        try {
            results = service.compile(documents).collectList().block();
        } catch (ProfileInheritanceCycleException e) {
            log.error("REJECTED: {}", e.getMessage());
            log.error("No Repository is instantiated from any profile in the cycle.");
            return EXIT_REJECTED;
        }

        for (ProfileCompilationResult result : results) {
            log.info("{}", format(result));
        }
        return EXIT_OK;
    }

    private static String format(ProfileCompilationResult result) {
        return switch (result) {
            case ProfileCompilationResult.ValidatedAbstract va ->
                "Profile '" + va.profile().id() + "' -> VALIDATED ABSTRACT behavior bundle; never mounted as a Repository.";
            case ProfileCompilationResult.InstantiatedRepository ir ->
                "Profile '" + ir.profile().id() + "' -> CONCRETE; instantiated Repository {id=" + ir.repository().id()
                + ", kind=" + ir.repository().kind().kindName() + ", nativePath=" + ir.repository().nativePath()
                + "}; mountable=" + ir.repository().isMountable() + ".";
        };
    }

    /**
     * Discovers the bundled profile YAML resource stems by scanning the classpath
     * {@code /profiles/} directory for {@code *.yaml} files. Package-manager-neutral:
     * production code never names a profile id.
     */
    private static List<String> bundledProfileInputs() throws IOException {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources = resolver.getResources("classpath:/profiles/*.yaml");
        return Arrays.stream(resources)
            .map(resource -> resource.getFilename().replace(".yaml", ""))
            .sorted()
            .toList();
    }

    private static String readYaml(String input) throws IOException {
        Path path = Path.of(input);
        if (Files.exists(path)) {
            return Files.readString(path);
        }
        String resource = "/profiles/" + input + ".yaml";
        try (InputStream in = ProfileCompilationMain.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("profile not found: '" + input + "' (no filesystem file and no classpath resource)");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
