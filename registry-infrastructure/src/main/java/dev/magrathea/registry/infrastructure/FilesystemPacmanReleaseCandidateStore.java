package dev.magrathea.registry.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidate;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateConflictException;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateReservation;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseCandidateStore;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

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

    private static final Map<Path, LocalReservationGate> LOCAL_GATES = new HashMap<>();

    private final Path root;
    private final Path identityRoot;
    private final ObjectMapper objectMapper;

    public FilesystemPacmanReleaseCandidateStore(Path dataDir) {
        this(dataDir, "");
    }

    public FilesystemPacmanReleaseCandidateStore(Path dataDir, String legacyRepositoryId) {
        this.root = dataDir.toAbsolutePath().normalize().resolve("release-candidates");
        this.identityRoot = root.resolve("identity");
        this.objectMapper = new ObjectMapper();
        migrateLegacyIndexes(legacyRepositoryId == null ? "" : legacyRepositoryId.trim());
    }

    private void migrateLegacyIndexes(String legacyRepositoryId) {
        if (!Files.isDirectory(identityRoot)) {
            return;
        }
        try (Stream<Path> files = Files.list(identityRoot)) {
            List<Path> indexes = files.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".json"))
                .toList();
            for (Path legacyIndex : indexes) {
                ObjectNode document;
                try {
                    document = (ObjectNode) objectMapper.readTree(legacyIndex.toFile());
                } catch (IOException readFailure) {
                    if (!Files.exists(legacyIndex)) {
                        continue;
                    }
                    throw readFailure;
                }
                if (document.hasNonNull("repositoryId")) {
                    continue;
                }
                if (legacyRepositoryId.isBlank()) {
                    throw new IllegalStateException("unscoped Pacman candidate indexes exist; configure "
                        + "registry.pacman.legacy-candidate-repository-id to migrate them safely");
                }
                PacmanReleaseCandidate candidate = readCandidateDocument(document);
                String legacyKey = legacyIdentityKey(candidate.packageIdentity());
                if (!legacyIndex.getFileName().toString().equals(legacyKey + ".json")
                        || !legacyKey.equals(requiredText(document, "identityKey"))) {
                    throw new IOException("legacy Pacman candidate index key does not match its identity");
                }
                migrateLegacyIndex(legacyRepositoryId, legacyIndex, candidate);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("failed to migrate legacy Pacman candidate identity indexes",
                failure);
        }
    }

    private void migrateLegacyIndex(String repositoryId, Path legacyIndex,
            PacmanReleaseCandidate candidate) throws IOException {
        FilesystemReservation reservation = (FilesystemReservation) reserveBlocking(repositoryId,
            candidate.packageIdentity());
        try {
            Path packageDocument = candidatePath(candidate.packageDigest());
            if (!Files.isRegularFile(packageDocument)
                    || !readCandidate(packageDocument).equals(candidate)) {
                throw new IOException("legacy Pacman identity index has no matching candidate document");
            }
            Path scopedIndex = identityIndex(repositoryId, candidate.packageIdentity());
            if (Files.exists(scopedIndex)) {
                PacmanReleaseCandidate existing = readIndex(scopedIndex, repositoryId,
                    candidate.packageIdentity());
                if (!existing.packageDigest().equals(candidate.packageDigest())) {
                    throw new IOException("legacy Pacman identity conflicts with the scoped candidate index");
                }
            } else {
                writeAtomically(scopedIndex,
                    documentBytes(identityDocument(repositoryId, candidate)));
            }
            Files.deleteIfExists(legacyIndex);
        } finally {
            reservation.releaseBlocking();
        }
    }

    private String legacyIdentityKey(PacmanPackageIdentity identity) {
        String canonical = identity.name() + "\n" + identity.version() + "\n"
            + identity.architecture() + "\n";
        MessageDigest md = Sha256Digest.newDigest();
        return Sha256Digest.hex(md.digest(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    @Override
    public Mono<PacmanReleaseCandidateReservation> reserve(String repositoryId,
            PacmanPackageIdentity identity) {
        if (repositoryId == null || repositoryId.isBlank()) {
            return Mono.error(new IllegalArgumentException("repositoryId must not be blank"));
        }
        Objects.requireNonNull(identity, "identity");
        return Mono.fromCallable(() -> reserveBlocking(repositoryId, identity))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private PacmanReleaseCandidateReservation reserveBlocking(String repositoryId,
            PacmanPackageIdentity identity) throws IOException {
        Files.createDirectories(identityRoot);
        Path lockPath = identityRoot.resolve(identityKey(repositoryId, identity) + ".lock");
        LocalReservationGate gate = retainLocalGate(lockPath);
        boolean semaphoreAcquired = false;
        FileChannel channel = null;
        FileLock fileLock = null;
        try {
            gate.semaphore.acquire();
            semaphoreAcquired = true;
            channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            fileLock = channel.lock();
            return new FilesystemReservation(repositoryId, identity, lockPath, gate, channel, fileLock);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            releaseLocalGate(lockPath, gate);
            throw new IOException("interrupted while reserving Pacman package identity", interrupted);
        } catch (IOException | RuntimeException failure) {
            try {
                if (fileLock != null) {
                    fileLock.release();
                }
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            try {
                if (channel != null) {
                    channel.close();
                }
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            } finally {
                if (semaphoreAcquired) {
                    gate.semaphore.release();
                }
                releaseLocalGate(lockPath, gate);
            }
            throw failure;
        }
    }

    private static LocalReservationGate retainLocalGate(Path lockPath) {
        synchronized (LOCAL_GATES) {
            LocalReservationGate gate = LOCAL_GATES.computeIfAbsent(lockPath,
                ignored -> new LocalReservationGate());
            gate.references++;
            return gate;
        }
    }

    private static void releaseLocalGate(Path lockPath, LocalReservationGate gate) {
        synchronized (LOCAL_GATES) {
            gate.references--;
            if (gate.references == 0) {
                LOCAL_GATES.remove(lockPath, gate);
            }
        }
    }

    private PacmanReleaseCandidate findBlocking(String repositoryId,
            PacmanPackageIdentity identity) throws IOException {
        Path identityIndex = identityIndex(repositoryId, identity);
        if (!Files.exists(identityIndex)) {
            return null;
        }
        return readIndex(identityIndex, repositoryId, identity);
    }

    private PacmanReleaseCandidate recordBlocking(String repositoryId,
            PacmanReleaseCandidate candidate) throws IOException {
        Files.createDirectories(root);
        Files.createDirectories(identityRoot);

        Path identityIndex = identityIndex(repositoryId, candidate.packageIdentity());
        if (Files.exists(identityIndex)) {
            PacmanReleaseCandidate existing = readIndex(identityIndex, repositoryId,
                candidate.packageIdentity());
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
            ensureIdentityIndex(repositoryId, existing);
            return existing;
        }

        writeAtomically(candidatePath, documentBytes(candidateDocument(candidate)));
        ensureIdentityIndex(repositoryId, candidate);
        return candidate;
    }

    private void ensureCandidateDocument(PacmanReleaseCandidate candidate) throws IOException {
        Path candidatePath = candidatePath(candidate.packageDigest());
        if (!Files.exists(candidatePath)) {
            writeAtomically(candidatePath, documentBytes(candidateDocument(candidate)));
        }
    }

    private void ensureIdentityIndex(String repositoryId, PacmanReleaseCandidate candidate)
            throws IOException {
        Path identityIndex = identityIndex(repositoryId, candidate.packageIdentity());
        if (Files.exists(identityIndex)) {
            PacmanReleaseCandidate existing = readIndex(identityIndex, repositoryId,
                candidate.packageIdentity());
            if (!existing.packageDigest().equals(candidate.packageDigest())) {
                throw new PacmanReleaseCandidateConflictException(existing, candidate.packageDigest());
            }
            return;
        }
        writeAtomically(identityIndex, documentBytes(identityDocument(repositoryId, candidate)));
    }

    private Path identityIndex(String repositoryId, PacmanPackageIdentity identity) {
        return identityRoot.resolve(identityKey(repositoryId, identity) + ".json");
    }

    private Path candidatePath(Digest digest) {
        return root.resolve(digest.hex() + ".json");
    }

    private String identityKey(String repositoryId, PacmanPackageIdentity identity) {
        String canonical = repositoryId.length() + ":" + repositoryId + "\n"
            + identity.name() + "\n" + identity.version() + "\n"
            + identity.architecture() + "\n";
        MessageDigest md = Sha256Digest.newDigest();
        return Sha256Digest.hex(md.digest(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    private PacmanReleaseCandidate readIndex(Path identityIndex, String repositoryId,
            PacmanPackageIdentity identity) throws IOException {
        ObjectNode document = (ObjectNode) objectMapper.readTree(identityIndex.toFile());
        if (!identityKey(repositoryId, identity).equals(requiredText(document, "identityKey"))
                || !repositoryId.equals(requiredText(document, "repositoryId"))) {
            throw new IOException("release candidate identity index does not match its repository scope");
        }
        PacmanReleaseCandidate candidate = readCandidateDocument(document);
        if (!candidate.packageIdentity().equals(identity)) {
            throw new IOException("release candidate identity index does not match its package identity");
        }
        return candidate;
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

    private ObjectNode identityDocument(String repositoryId, PacmanReleaseCandidate candidate) {
        ObjectNode document = objectMapper.createObjectNode();
        document.put("repositoryId", repositoryId);
        document.put("identityKey", identityKey(repositoryId, candidate.packageIdentity()));
        document.put("candidateId", candidate.candidateId());
        document.put("packageName", candidate.packageIdentity().name());
        document.put("packageVersion", candidate.packageIdentity().version());
        document.put("architecture", candidate.packageIdentity().architecture());
        document.put("packageSize", candidate.packageSize());
        return document;
    }

    private final class FilesystemReservation implements PacmanReleaseCandidateReservation {
        private final String repositoryId;
        private final PacmanPackageIdentity identity;
        private final Path lockPath;
        private final LocalReservationGate gate;
        private final FileChannel channel;
        private final FileLock fileLock;
        private final AtomicBoolean released = new AtomicBoolean();

        private FilesystemReservation(String repositoryId, PacmanPackageIdentity identity,
                Path lockPath, LocalReservationGate gate, FileChannel channel, FileLock fileLock) {
            this.repositoryId = repositoryId;
            this.identity = identity;
            this.lockPath = lockPath;
            this.gate = gate;
            this.channel = channel;
            this.fileLock = fileLock;
        }

        @Override
        public Mono<PacmanReleaseCandidate> findPackage() {
            if (released.get()) {
                return Mono.error(new IllegalStateException("Pacman identity reservation is released"));
            }
            return Mono.fromCallable(() -> findBlocking(repositoryId, identity))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(Mono::justOrEmpty);
        }

        @Override
        public Mono<PacmanReleaseCandidate> record(PacmanReleaseCandidate candidate) {
            if (released.get()) {
                return Mono.error(new IllegalStateException("Pacman identity reservation is released"));
            }
            if (!identity.equals(candidate.packageIdentity())) {
                return Mono.error(new IllegalArgumentException(
                    "release candidate identity differs from its reservation"));
            }
            return Mono.fromCallable(() -> recordBlocking(repositoryId, candidate))
                .subscribeOn(Schedulers.boundedElastic());
        }

        @Override
        public Mono<Void> release() {
            return Mono.fromRunnable(this::releaseBlocking)
                .subscribeOn(Schedulers.boundedElastic()).then();
        }

        private void releaseBlocking() {
            if (!released.compareAndSet(false, true)) {
                return;
            }
            IOException failure = null;
            try {
                fileLock.release();
            } catch (IOException releaseFailure) {
                failure = releaseFailure;
            }
            try {
                channel.close();
            } catch (IOException closeFailure) {
                if (failure == null) {
                    failure = closeFailure;
                } else {
                    failure.addSuppressed(closeFailure);
                }
            } finally {
                gate.semaphore.release();
                releaseLocalGate(lockPath, gate);
            }
            if (failure != null) {
                throw new UncheckedIOException("failed to release Pacman identity reservation", failure);
            }
        }
    }

    private static final class LocalReservationGate {
        private final Semaphore semaphore = new Semaphore(1);
        private int references;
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
