package dev.magrathea.registry.bootstrap;

import dev.magrathea.registry.application.ProfileCompilationResult;
import dev.magrathea.registry.application.ProfileCompilationService;
import dev.magrathea.registry.application.ProfileInheritanceCycleException;
import dev.magrathea.registry.infrastructure.SnakeYamlProfileParser;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Runnable prototype main for profile compilation (REQ-PRO-001).
 *
 * <p>Composition root: loads profile YAML, parses it via the infrastructure adapter,
 * compiles the profile set via the application use case, and prints the result
 * (validated abstract vs instantiated repository). With no arguments it compiles the
 * bundled sample profiles; with arguments it compiles the given profile files or
 * classpath resource stems (relative to {@code /profiles/}).</p>
 */
public final class ProfileCompilationMain {

    public static void main(String[] args) throws IOException {
        List<String> inputs = args.length > 0 ? List.of(args) : List.of("maven-hosted", "team-releases");

        ProfileYamlParser parser = new SnakeYamlProfileParser();
        ProfileCompilationService service = new ProfileCompilationService();

        List<ProfileDocument> documents = new ArrayList<>();
        for (String input : inputs) {
            String yaml = readYaml(input);
            documents.add(parser.parse(yaml).block());
        }

        System.out.println("Magrathea Registry profile-compilation prototype (REQ-PRO-001)");
        System.out.println("Compiling " + documents.size() + " profile(s): " + inputs);

        try {
            List<ProfileCompilationResult> results = service.compile(documents).collectList().block();
            for (ProfileCompilationResult result : results) {
                System.out.println("  " + format(result));
            }
        } catch (ProfileInheritanceCycleException e) {
            System.out.println("  REJECTED: " + e.getMessage());
            System.out.println("  No Repository is instantiated from any profile in the cycle.");
        }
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
