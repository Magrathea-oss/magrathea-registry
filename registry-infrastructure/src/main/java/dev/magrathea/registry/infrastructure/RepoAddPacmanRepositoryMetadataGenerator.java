package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.PacmanArchitectureMetadata;
import dev.magrathea.registry.repositoryapplication.PacmanGeneratedMetadata;
import dev.magrathea.registry.repositoryapplication.PacmanMetadataGenerationUnavailableException;
import dev.magrathea.registry.repositoryapplication.PacmanPackageSource;
import dev.magrathea.registry.repositoryapplication.PacmanRepositoryMetadataGenerator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Filesystem-backed adapter that delegates native Pacman database and file-list generation to
 * the maintained {@code repo-add} utility. Package inputs and generated metadata remain on disk;
 * the application receives only cold bounded streams and opaque cleanup ownership.
 */
public final class RepoAddPacmanRepositoryMetadataGenerator implements PacmanRepositoryMetadataGenerator {

    private static final int COPY_BUFFER_SIZE = 64 * 1024;
    private static final int MAX_BATCH_SIZE = 128;
    private static final String WORKSPACE_LOCK = ".workspace.lock";
    private static final Map<Path, LocalRootGate> LOCAL_ROOT_GATES = new HashMap<>();

    private final Path workspaceRoot;
    private final String executable;
    private final int maximumPackageCount;
    private final long maximumInputBytes;
    private final long maximumMetadataBytes;
    private final Duration processTimeout;
    private final DigestCalculator digestCalculator;

    public RepoAddPacmanRepositoryMetadataGenerator(Path dataDirectory, String executable,
            int maximumPackageCount, long maximumInputBytes, long maximumMetadataBytes,
            Duration processTimeout, DigestCalculator digestCalculator) {
        this.workspaceRoot = Objects.requireNonNull(dataDirectory, "dataDirectory")
            .toAbsolutePath().normalize().resolve("pacman-metadata-work");
        if (executable == null || executable.isBlank()) {
            throw new IllegalArgumentException("repo-add executable must not be blank");
        }
        this.executable = executable;
        if (maximumPackageCount < 1 || maximumInputBytes < 1L || maximumMetadataBytes < 1L) {
            throw new IllegalArgumentException("Pacman metadata generation bounds must be positive");
        }
        this.maximumPackageCount = maximumPackageCount;
        this.maximumInputBytes = maximumInputBytes;
        this.maximumMetadataBytes = maximumMetadataBytes;
        this.processTimeout = Objects.requireNonNull(processTimeout, "processTimeout");
        if (processTimeout.isNegative() || processTimeout.isZero()) {
            throw new IllegalArgumentException("repo-add process timeout must be positive");
        }
        this.digestCalculator = Objects.requireNonNull(digestCalculator, "digestCalculator");
        recoverAbandonedWorkspaces();
    }

    @Override
    public Mono<PacmanGeneratedMetadata> generate(String repositoryId, String repositoryName,
            List<String> architectures, List<PacmanPackageSource> packages) {
        List<String> targets = List.copyOf(Objects.requireNonNull(architectures, "architectures"));
        List<PacmanPackageSource> inputs = List.copyOf(Objects.requireNonNull(packages, "packages"));
        return Mono.defer(() -> {
            validateInputs(repositoryId, repositoryName, targets, inputs);
            AtomicReference<Workspace> workspaceRef = new AtomicReference<>();
            return Mono.fromCallable(this::createWorkspace)
                .subscribeOn(Schedulers.boundedElastic())
                .doOnNext(workspaceRef::set)
                .flatMap(workspace -> stagePackages(workspace, repositoryId, inputs)
                    .then(generateArchitectures(workspace, repositoryId, repositoryName, targets, inputs))
                    .map(outputs -> new PacmanGeneratedMetadata(outputs, workspace.cleanup()))
                    .onErrorResume(failure -> cleanupAfterFailure(workspace, repositoryId, failure)))
                .onErrorMap(failure -> typed(repositoryId, failure))
                .doFinally(signal -> {
                    if (signal == reactor.core.publisher.SignalType.CANCEL) {
                        Workspace workspace = workspaceRef.get();
                        if (workspace != null) {
                            Schedulers.boundedElastic().schedule(workspace::cleanupBlocking);
                        }
                    }
                });
        });
    }

    private void validateInputs(String repositoryId, String repositoryName, List<String> architectures,
            List<PacmanPackageSource> packages) {
        if (repositoryId == null || repositoryId.isBlank()) {
            throw new IllegalArgumentException("repositoryId must not be blank");
        }
        requireSegment(repositoryName, "repositoryName");
        if (architectures.isEmpty() || new HashSet<>(architectures).size() != architectures.size()) {
            throw new IllegalArgumentException("supported architectures must be non-empty and unique");
        }
        Set<String> targets = new HashSet<>();
        for (String architecture : architectures) {
            requireSegment(architecture, "architecture");
            if (architecture.equals("any")) {
                throw new IllegalArgumentException("client architecture must not be 'any'");
            }
            targets.add(architecture);
        }
        if (packages.isEmpty() || packages.size() > maximumPackageCount) {
            throw new IllegalArgumentException("package count is outside the configured metadata bound");
        }
        long total = 0L;
        Set<NativePath> identities = new HashSet<>();
        for (PacmanPackageSource source : packages) {
            if (!identities.add(source.identity().nativePath())) {
                throw new IllegalArgumentException("package set repeats a canonical identity");
            }
            String packageArchitecture = source.identity().architecture();
            if (!packageArchitecture.equals("any") && !targets.contains(packageArchitecture)) {
                throw new IllegalArgumentException("package architecture is not configured for this repository");
            }
            if (source.size() < 1L) {
                throw new IllegalArgumentException("Pacman package input must not be empty");
            }
            total = Math.addExact(total, source.size());
            if (total > maximumInputBytes) {
                throw new IllegalArgumentException("package set exceeds the configured generation capacity");
            }
        }
    }

    private Mono<Void> stagePackages(Workspace workspace, String repositoryId,
            List<PacmanPackageSource> packages) {
        return Flux.fromIterable(packages)
            .concatMap(source -> stagePackage(workspace, repositoryId, source))
            .then();
    }

    private Mono<Void> stagePackage(Workspace workspace, String repositoryId, PacmanPackageSource source) {
        Path packagePath = workspace.inputDirectory.resolve(source.identity().canonicalFilename());
        AtomicLong written = new AtomicLong();
        Mono<OutputStream> open = Mono.fromCallable(() -> Files.newOutputStream(packagePath,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))
            .subscribeOn(Schedulers.boundedElastic());
        return Mono.usingWhen(open,
                output -> source.content()
                    .concatMap(buffer -> Mono.fromRunnable(() -> writePackageChunk(output, buffer,
                        written, source.size())).subscribeOn(Schedulers.boundedElastic()))
                    .then(),
                this::closeOutput,
                (output, failure) -> closeOutput(output),
                this::closeOutput)
            .then(Mono.fromCallable(() -> {
                if (written.get() != source.size() || Files.size(packagePath) != source.size()) {
                    throw new IOException("staged Pacman package length differs from its manifest");
                }
                return packagePath;
            }).subscribeOn(Schedulers.boundedElastic()))
            .flatMap(path -> digestCalculator.computeStreamed(ChunkedFileStreams.stream(path)))
            .flatMap(actual -> {
                if (!actual.equals(source.digest())) {
                    return Mono.<Void>error(new IOException("staged Pacman package Digest differs from its manifest"));
                }
                return Mono.<Void>empty();
            })
            .onErrorMap(failure -> typed(repositoryId, failure));
    }

    private Mono<List<PacmanArchitectureMetadata>> generateArchitectures(Workspace workspace,
            String repositoryId, String repositoryName, List<String> architectures,
            List<PacmanPackageSource> packages) {
        return Flux.fromIterable(architectures)
            .concatMap(architecture -> generateArchitecture(workspace, repositoryId,
                repositoryName, architecture, packages))
            .collectList();
    }

    private Mono<PacmanArchitectureMetadata> generateArchitecture(Workspace workspace,
            String repositoryId, String repositoryName, String architecture,
            List<PacmanPackageSource> packages) {
        List<PacmanPackageSource> selected = packages.stream()
            .filter(source -> source.identity().architecture().equals("any")
                || source.identity().architecture().equals(architecture))
            .sorted(java.util.Comparator.comparing(source -> source.identity().canonicalFilename()))
            .toList();
        Set<String> packageVersions = new HashSet<>();
        for (PacmanPackageSource source : selected) {
            String packageVersion = source.identity().name() + "-" + source.identity().version();
            if (!packageVersions.add(packageVersion)) {
                return Mono.error(new PacmanMetadataGenerationUnavailableException(repositoryId));
            }
        }
        Path repositoryDirectory = workspace.root.resolve(architecture);
        Path databasePath = repositoryDirectory.resolve(repositoryName + ".db.tar.gz");
        Path fileListPath = repositoryDirectory.resolve(repositoryName + ".files.tar.gz");
        return Mono.fromCallable(() -> {
                Files.createDirectories(repositoryDirectory);
                List<Path> linkedPackages = new ArrayList<>();
                for (PacmanPackageSource source : selected) {
                    Path staged = workspace.inputDirectory.resolve(source.identity().canonicalFilename());
                    Path linked = repositoryDirectory.resolve(source.identity().canonicalFilename());
                    Files.createLink(linked, staged);
                    linkedPackages.add(linked);
                }
                if (linkedPackages.isEmpty()) {
                    createEmptyArchive(databasePath);
                    createEmptyArchive(fileListPath);
                } else {
                    for (int start = 0; start < linkedPackages.size(); start += MAX_BATCH_SIZE) {
                        List<String> command = new ArrayList<>();
                        command.add(executable);
                        command.add("--nocolor");
                        command.add("--new");
                        command.add(databasePath.toString());
                        int end = Math.min(start + MAX_BATCH_SIZE, linkedPackages.size());
                        for (int index = start; index < end; index++) {
                            command.add(linkedPackages.get(index).toString());
                        }
                        runRepoAdd(command);
                    }
                }
                if (!Files.isRegularFile(databasePath, LinkOption.NOFOLLOW_LINKS)
                        || !Files.isRegularFile(fileListPath, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("repo-add did not produce both metadata archives");
                }
                long databaseSize = Files.size(databasePath);
                long fileListSize = Files.size(fileListPath);
                if (databaseSize > maximumMetadataBytes || fileListSize > maximumMetadataBytes) {
                    throw new IOException("generated Pacman metadata exceeds its configured bound");
                }
                return new PacmanArchitectureMetadata(architecture,
                    ChunkedFileStreams.stream(databasePath), databaseSize,
                    ChunkedFileStreams.stream(fileListPath), fileListSize);
            })
            .subscribeOn(Schedulers.boundedElastic())
            .onErrorMap(failure -> typed(repositoryId, failure));
    }

    private void createEmptyArchive(Path path) throws IOException {
        try (OutputStream file = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
                GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(file);
                TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            tar.finish();
        }
    }

    private void runRepoAdd(List<String> command) throws IOException {
        Process process = new ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
        try {
            process.getOutputStream().close();
            if (!process.waitFor(processTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new IOException("repo-add exceeded its configured process timeout");
            }
            if (process.exitValue() != 0) {
                throw new IOException("repo-add failed to generate valid Pacman metadata");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("repo-add was interrupted", interrupted);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private void writePackageChunk(OutputStream output, ByteBuffer content,
            AtomicLong written, long expectedSize) {
        ByteBuffer source = content.asReadOnlyBuffer();
        byte[] buffer = new byte[Math.min(COPY_BUFFER_SIZE, Math.max(1, source.remaining()))];
        try {
            while (source.hasRemaining()) {
                int count = Math.min(source.remaining(), buffer.length);
                long total = Math.addExact(written.get(), count);
                if (total > expectedSize) {
                    throw new IOException("package stream exceeded its recorded size");
                }
                source.get(buffer, 0, count);
                output.write(buffer, 0, count);
                written.set(total);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private Mono<Void> closeOutput(OutputStream output) {
        return Mono.fromRunnable(() -> {
            try {
                output.close();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).subscribeOn(Schedulers.boundedElastic()).then();
    }

    private Mono<PacmanGeneratedMetadata> cleanupAfterFailure(Workspace workspace,
            String repositoryId, Throwable failure) {
        return workspace.cleanup()
            .then(Mono.error(typed(repositoryId, failure)));
    }

    private PacmanMetadataGenerationUnavailableException typed(String repositoryId, Throwable failure) {
        if (failure instanceof PacmanMetadataGenerationUnavailableException unavailable) {
            return unavailable;
        }
        return new PacmanMetadataGenerationUnavailableException(repositoryId, failure);
    }

    private Workspace createWorkspace() throws IOException {
        Files.createDirectories(workspaceRoot);
        try (LockHandle ignored = lockRoot()) {
            Path root = Files.createTempDirectory(workspaceRoot, "generation-");
            Path inputDirectory = Files.createDirectory(root.resolve("input"));
            FileChannel channel = FileChannel.open(root.resolve(WORKSPACE_LOCK),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            FileLock lock = channel.lock();
            return new Workspace(root, inputDirectory, channel, lock);
        }
    }

    private void recoverAbandonedWorkspaces() {
        try {
            Files.createDirectories(workspaceRoot);
            try (LockHandle ignored = lockRoot(); Stream<Path> children = Files.list(workspaceRoot)) {
                children.filter(path -> path.getFileName().toString().startsWith("generation-"))
                    .forEach(this::removeIfAbandoned);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("failed to recover Pacman metadata workspaces", failure);
        }
    }

    private void removeIfAbandoned(Path root) {
        Path lockPath = root.resolve(WORKSPACE_LOCK);
        if (!Files.exists(lockPath)) {
            deleteQuietly(root);
            return;
        }
        try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.WRITE)) {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException activeInThisProcess) {
                return;
            }
            if (lock == null) {
                return;
            }
            try (lock) {
                deleteQuietly(root);
            }
        } catch (IOException ignored) {
            // A concurrent process owns or is cleaning this workspace; leave it for a later recovery pass.
        }
    }

    private LockHandle lockRoot() throws IOException {
        Path lockPath = workspaceRoot.resolve(".recovery.lock").toAbsolutePath().normalize();
        LocalRootGate gate = retainLocalRootGate(lockPath);
        boolean semaphoreAcquired = false;
        FileChannel channel = null;
        try {
            gate.semaphore.acquire();
            semaphoreAcquired = true;
            channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            return new LockHandle(lockPath, gate, channel, channel.lock());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            releaseFailedRootLock(lockPath, gate, channel, semaphoreAcquired, interrupted);
            throw new IOException("interrupted while locking Pacman metadata workspace root", interrupted);
        } catch (IOException | RuntimeException failure) {
            releaseFailedRootLock(lockPath, gate, channel, semaphoreAcquired, failure);
            throw failure;
        }
    }

    private static LocalRootGate retainLocalRootGate(Path lockPath) {
        synchronized (LOCAL_ROOT_GATES) {
            LocalRootGate gate = LOCAL_ROOT_GATES.computeIfAbsent(lockPath,
                ignored -> new LocalRootGate());
            gate.references++;
            return gate;
        }
    }

    private static void releaseLocalRootGate(Path lockPath, LocalRootGate gate) {
        synchronized (LOCAL_ROOT_GATES) {
            gate.references--;
            if (gate.references == 0) {
                LOCAL_ROOT_GATES.remove(lockPath, gate);
            }
        }
    }

    private static void releaseFailedRootLock(Path lockPath, LocalRootGate gate,
            FileChannel channel, boolean semaphoreAcquired, Throwable failure) {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
        }
        if (semaphoreAcquired) {
            gate.semaphore.release();
        }
        releaseLocalRootGate(lockPath, gate);
    }

    private void deleteQuietly(Path path) {
        try {
            if (!Files.exists(path)) {
                return;
            }
            try (Stream<Path> entries = Files.walk(path)) {
                for (Path entry : entries.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(entry);
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void requireSegment(String value, String label) {
        if (value == null || value.isBlank() || value.length() > 255
                || value.equals(".") || value.equals("..") || value.indexOf('/') >= 0
                || value.indexOf('\\') >= 0 || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(label + " is not a safe Native Path segment");
        }
    }

    private final class Workspace {
        private final Path root;
        private final Path inputDirectory;
        private final FileChannel channel;
        private final FileLock lock;
        private boolean closed;

        private Workspace(Path root, Path inputDirectory, FileChannel channel, FileLock lock) {
            this.root = root;
            this.inputDirectory = inputDirectory;
            this.channel = channel;
            this.lock = lock;
        }

        private Mono<Void> cleanup() {
            return Mono.fromRunnable(this::cleanupBlocking)
                .subscribeOn(Schedulers.boundedElastic())
                .then();
        }

        private synchronized void cleanupBlocking() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                lock.release();
                channel.close();
                try (LockHandle ignored = lockRoot()) {
                    deleteQuietly(root);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }

    private static final class LockHandle implements AutoCloseable {
        private final Path lockPath;
        private final LocalRootGate gate;
        private final FileChannel channel;
        private final FileLock lock;

        private LockHandle(Path lockPath, LocalRootGate gate, FileChannel channel, FileLock lock) {
            this.lockPath = lockPath;
            this.gate = gate;
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public void close() throws IOException {
            IOException failure = null;
            try {
                lock.release();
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
                releaseLocalRootGate(lockPath, gate);
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    private static final class LocalRootGate {
        private final Semaphore semaphore = new Semaphore(1);
        private int references;
    }
}
