package dev.magrathea.registry.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidate;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateConflictException;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateStore;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;

/**
 * Filesystem adapter for immutable package release candidates (REQ-PAC-001, ADR 013).
 *
 * <p>Candidates live under a dedicated {@code release-candidates/} area and are addressed
 * by the package Digest. A canonical identity index lives under
 * {@code release-candidates/identity/} and maps the inspected package identity to its retained
 * candidate Digest. An existing identity with the same Digest is idempotent; an existing identity
 * with a different Digest is a typed conflict and overwrites nothing. This adapter does not
 * create a Reference or make any candidate visible through distribution routes.</p>
 */
public final class FilesystemPacmanReleaseCandidateStore implements PacmanReleaseCandidateStore {

    private final Path root;
    private final Path identityRoot;
    private final ObjectMapper objectMapper;

    public FilesystemPacmanReleaseCandidateStore(Path dataDir) {
        this.root = dataDir.toAbsolutePath().normalize().resolve("release-candidates");
        this.identityRoot = root.resolve("identity");
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public Mono<PacmanReleaseCandidate> findPackage(PacmanPackageIdentity identity) {
        return Mono.fromCallable(() -> findBlocking(identity))
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(Mono::justOrEmpty);
    }

    @Override
    public Mono<PacmanReleaseCandidate> record(PacmanReleaseCandidate candidate) {
        return Mono.fromCallable(() -> recordBlocking(candidate))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private PacmanReleaseCandidate findBlocking(PacmanPackageIdentity identity) throws IOException {
        Files.createDirectories(identityRoot);
        Path identityIndex = identityIndex(identity);
        if (!Files.exists(identityIndex)) {
            return null;
        }
        return readIndex(identityIndex);
    }

    private PacmanReleaseCandidate recordBlocking(PacmanReleaseCandidate candidate) throws IOException {
        Files.createDirectories(root);
        Files.createDirectories(identityRoot);

        Path identityIndex = identityIndex(candidate.packageIdentity());
        if (Files.exists(identityIndex)) {
            PacmanReleaseCandidate existing = readIndex(identityIndex);
            if (!existing.packageDigest().equals(candidate.packageDigest())) {
                throw new PacmanReleaseCandidateConflictException(existing, candidate.packageDigest());
            }
            ensureCandidateDocument(existing);
            return existing;
        }

        Path candidatePath = candidatePath(candidate.packageDigest());
        if (Files.exists(candidatePath)) {
            PacmanReleaseCandidate existing = readCandidate(candidatePath);
            if (!existing.packageIdentity().equals(candidate.packageIdentity())) {
                throw new PacmanReleaseCandidateConflictException(existing, candidate.packageDigest());
            }
            ensureIdentityIndex(existing);
            return existing;
        }

        writeAtomically(candidatePath, documentBytes(candidateDocument(candidate)));
        ensureIdentityIndex(candidate);
        return candidate;
    }

    private void ensureCandidateDocument(PacmanReleaseCandidate candidate) throws IOException {
        Path candidatePath = candidatePath(candidate.packageDigest());
        if (!Files.exists(candidatePath)) {
            writeAtomically(candidatePath, documentBytes(candidateDocument(candidate)));
        }
    }

    private void ensureIdentityIndex(PacmanReleaseCandidate candidate) throws IOException {
        Path identityIndex = identityIndex(candidate.packageIdentity());
        if (Files.exists(identityIndex)) {
            PacmanReleaseCandidate existing = readIndex(identityIndex);
            if (!existing.packageDigest().equals(candidate.packageDigest())) {
                throw new PacmanReleaseCandidateConflictException(existing, candidate.packageDigest());
            }
            return;
        }
        writeAtomically(identityIndex, documentBytes(identityDocument(candidate)));
    }

    private Path identityIndex(PacmanPackageIdentity identity) {
        return identityRoot.resolve(identityKey(identity) + ".json");
    }

    private Path candidatePath(Digest digest) {
        return root.resolve(digest.hex() + ".json");
    }

    private String identityKey(PacmanPackageIdentity identity) {
        String canonical = identity.name() + "\n" + identity.version() + "\n"
            + identity.architecture() + "\n";
        MessageDigest md = Sha256Digest.newDigest();
        return Sha256Digest.hex(md.digest(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    private PacmanReleaseCandidate readIndex(Path identityIndex) throws IOException {
        return readCandidateDocument((ObjectNode) objectMapper.readTree(identityIndex.toFile()));
    }

    private PacmanReleaseCandidate readCandidate(Path candidateFile) throws IOException {
        return readCandidateDocument((ObjectNode) objectMapper.readTree(candidateFile.toFile()));
    }

    private PacmanReleaseCandidate readCandidateDocument(ObjectNode document) throws IOException {
        String candidateId = document.path("candidateId").asText();
        if (!candidateId.startsWith("sha256:")) {
            throw new IOException("release candidate document has no canonical Digest identifier");
        }
        String digestHex = candidateId.substring("sha256:".length());
        String packageName = requiredText(document, "packageName");
        String packageVersion = requiredText(document, "packageVersion");
        String architecture = requiredText(document, "architecture");
        long packageSize = document.path("packageSize").asLong();
        return new PacmanReleaseCandidate(new Digest(digestHex),
            new PacmanPackageIdentity(packageName, packageVersion, architecture), packageSize);
    }

    private ObjectNode candidateDocument(PacmanReleaseCandidate candidate) {
        ObjectNode document = objectMapper.createObjectNode();
        document.put("candidateId", candidate.candidateId());
        document.put("packageName", candidate.packageIdentity().name());
        document.put("packageVersion", candidate.packageIdentity().version());
        document.put("architecture", candidate.packageIdentity().architecture());
        document.put("nativePath", candidate.packageIdentity().nativePath().toString());
        document.put("packageSize", candidate.packageSize());
        return document;
    }

    private ObjectNode identityDocument(PacmanReleaseCandidate candidate) {
        ObjectNode document = objectMapper.createObjectNode();
        document.put("identityKey", identityKey(candidate.packageIdentity()));
        document.put("candidateId", candidate.candidateId());
        document.put("packageName", candidate.packageIdentity().name());
        document.put("packageVersion", candidate.packageIdentity().version());
        document.put("architecture", candidate.packageIdentity().architecture());
        document.put("packageSize", candidate.packageSize());
        return document;
    }

    private void writeAtomically(Path target, byte[] content) throws IOException {
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            Files.write(temp, content);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (FileAlreadyExistsException concurrent) {
            // The candidate is immutable. A concurrent writer that wins the target first
            // establishes the canonical document; this writer never replaces it.
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String requiredText(ObjectNode document, String field) throws IOException {
        String value = document.path(field).asText();
        if (value.isBlank()) {
            throw new IOException("release candidate document has no " + field);
        }
        return value;
    }

    private byte[] documentBytes(ObjectNode document) {
        try {
            return objectMapper.writeValueAsBytes(document);
        } catch (IOException failure) {
            throw new IllegalStateException("failed to serialize Pacman release candidate document", failure);
        }
    }
}
