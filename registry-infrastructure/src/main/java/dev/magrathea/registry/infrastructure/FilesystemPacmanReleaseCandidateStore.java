package dev.magrathea.registry.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidate;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateStore;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Filesystem adapter for immutable package release candidates (REQ-PAC-001, ADR 013).
 *
 * <p>Candidates live under a dedicated {@code release-candidates/} area and are addressed
 * by the package Digest. An existing candidate is returned unchanged, so an identical
 * submission is idempotent. This adapter does not create a Reference or make any candidate
 * visible through distribution routes; it only preserves inspected package state across a
 * later fail-closed signing or release-generation failure.</p>
 */
public final class FilesystemPacmanReleaseCandidateStore implements PacmanReleaseCandidateStore {

    private final Path root;
    private final ObjectMapper objectMapper;

    public FilesystemPacmanReleaseCandidateStore(Path dataDir) {
        this.root = dataDir.toAbsolutePath().normalize().resolve("release-candidates");
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public Mono<PacmanReleaseCandidate> record(PacmanReleaseCandidate candidate) {
        return Mono.fromCallable(() -> recordBlocking(candidate))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private PacmanReleaseCandidate recordBlocking(PacmanReleaseCandidate candidate) throws IOException {
        Files.createDirectories(root);
        Path target = resolve(candidate);
        if (Files.exists(target)) {
            return read(target);
        }
        Path temp = Files.createTempFile(root, "candidate-", ".json.tmp");
        try {
            Files.write(temp, objectMapper.writeValueAsBytes(document(candidate)));
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            return candidate;
        } catch (FileAlreadyExistsException concurrent) {
            return read(target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private Path resolve(PacmanReleaseCandidate candidate) {
        return root.resolve(candidate.packageDigest().hex() + ".json");
    }

    private PacmanReleaseCandidate read(Path candidateFile) throws IOException {
        ObjectNode document = (ObjectNode) objectMapper.readTree(candidateFile.toFile());
        String candidateId = document.path("candidateId").asText();
        String digestPrefix = "sha256:";
        if (!candidateId.startsWith(digestPrefix)) {
            throw new IOException("release candidate document has no canonical Digest identifier");
        }
        String digestHex = candidateId.substring(digestPrefix.length());
        if (candidateId.contains(":") && !candidateId.equals("sha256:" + digestHex)) {
            throw new IOException("release candidate document has a malformed Digest identifier");
        }
        String packageName = requiredText(document, "packageName");
        String packageVersion = requiredText(document, "packageVersion");
        String architecture = requiredText(document, "architecture");
        long packageSize = document.path("packageSize").asLong();
        return new PacmanReleaseCandidate(new Digest(digestHex),
            new PacmanPackageIdentity(packageName, packageVersion, architecture), packageSize);
    }

    private ObjectNode document(PacmanReleaseCandidate candidate) {
        ObjectNode document = objectMapper.createObjectNode();
        document.put("candidateId", candidate.candidateId());
        document.put("packageName", candidate.packageIdentity().name());
        document.put("packageVersion", candidate.packageIdentity().version());
        document.put("architecture", candidate.packageIdentity().architecture());
        document.put("nativePath", candidate.packageIdentity().nativePath().toString());
        document.put("packageSize", candidate.packageSize());
        return document;
    }

    private static String requiredText(ObjectNode document, String field) throws IOException {
        String value = document.path(field).asText();
        if (value.isBlank()) {
            throw new IOException("release candidate document has no " + field);
        }
        return value;
    }
}
