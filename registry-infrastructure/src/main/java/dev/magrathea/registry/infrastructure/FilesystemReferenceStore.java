package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.ReferenceEntry;
import dev.magrathea.registry.repositoryapplication.ReferenceExistsException;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Infrastructure adapter implementing the {@link ReferenceStore} port as a
 * small durable reference store on the filesystem (REQ-REF-001, REQ-MVN-001).
 *
 * <p>References bind a Native Path to a Blob Digest and live under a
 * configurable data directory ({@code registry-data}/references/{repository}).
 * Publication is all-or-nothing even across process termination, using a
 * commit-marker design consistent with the baseline "transient upload
 * sessions": every reference of the set is first staged into a private
 * staging directory, then the whole set is committed by forcing its files and
 * creating one commit-marker file. A reader only serves a reference set when its commit marker is
 * present, so a partially staged set (e.g. artifact staged but checksum sidecar
 * or A-level metadata not yet) is never observable, and a termination between
 * staging and commit leaves no visible partial state. A recovery pass removes
 * any staged/partial set that has no commit marker.</p>
 *
 * <p>Publication is conditional and single-writer safe. Writers serialize on a
 * per-repository OS file lock ({@code commits/claim}); process termination releases
 * the lock without depending on startup cleanup. Concurrent writers cannot both commit
 * different content to the same Native
 * Path (no last-wins): a publication is rejected with
 * {@link ReferenceExistsException} (409 Conflict) when the latest committed
 * session already binds a staged Native Path to a different Digest, and
 * re-publishing an identical Digest at an existing Native Path is idempotent
 * (a no-op success). The blocking filesystem calls are isolated on a dedicated
 * scheduler.</p>
 */
public final class FilesystemReferenceStore implements ReferenceStore, AutoCloseable {

    private static final String COMMIT_SUFFIX = ".commit";
    private static final String CLAIM_FILE = "claim";
    private static final String PENDING_PREFIX = "pending-";
    private static final int MAX_CLAIM_ATTEMPTS = 64;
    private static final long CLAIM_BACKOFF_MILLIS = 2L;
    private static final ConcurrentHashMap<Path, ReentrantLock> PROCESS_CLAIMS = new ConcurrentHashMap<>();

    private final Path referencesDir;
    private final FilesystemStartupGuard.Lease startupLease;

    public FilesystemReferenceStore(Path dataDir) {
        Path root = Objects.requireNonNull(dataDir, "dataDir").toAbsolutePath().normalize();
        this.referencesDir = root.resolve("references");
        try {
            this.startupLease = FilesystemStartupGuard.recover(root, "references", this::recoverBlocking);
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException("unable to recover the filesystem Reference store", failure);
        }
    }

    @Override
    public void close() throws IOException {
        startupLease.close();
    }

    @Override
    public Mono<Void> publish(String repositoryId, List<ReferenceEntry> entries) {
        AtomicBoolean cancelled = new AtomicBoolean();
        return Mono.fromCallable(() -> {
            publishBlocking(repositoryId, entries, Map.of(), cancelled::get);
            return (Void) null;
        }).doOnCancel(() -> cancelled.set(true)).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<Void> publishConditional(String repositoryId, List<ReferenceEntry> entries,
            NativePath conditionalPath, Optional<Digest> expectedRevision) {
        List<ReferenceEntry> publication = List.copyOf(entries);
        AtomicBoolean cancelled = new AtomicBoolean();
        return Mono.fromCallable(() -> {
            if (publication.stream().noneMatch(entry -> entry.path().equals(conditionalPath))) {
                throw new IllegalArgumentException("The conditional path must belong to the publication");
            }
            publishBlocking(repositoryId, publication, Map.of(conditionalPath, expectedRevision), cancelled::get);
            return (Void) null;
        }).doOnCancel(() -> cancelled.set(true)).subscribeOn(Schedulers.boundedElastic());
    }

    private void publishBlocking(String repositoryId, List<ReferenceEntry> entries,
            Map<NativePath, Optional<Digest>> expectedRevisions, BooleanSupplier cancelled) throws IOException {
        // Writers serialize on a per-repository commit claim so a conditional
        // check always runs against a stable latest committed set (no last-wins).
        ensureRepositoryDirectories(repositoryId);
        for (int attempt = 0; attempt < MAX_CLAIM_ATTEMPTS; attempt++) {
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                return;
            }
            Path sessionDir = reservePendingSessionDir(repositoryId);
            Path commitMarker = null;
            RepositoryClaim claim = null;
            boolean committed = false;
            try {
                // Stage every reference in a private directory. The committed numeric
                // sequence is assigned later, under the repository commit claim.
                for (ReferenceEntry entry : entries) {
                    failIfCancelled(cancelled);
                    Path target = resolveSafely(sessionDir, entry.path());
                    Files.createDirectories(target.getParent());
                    Files.write(target, entry.digest().hex().getBytes(StandardCharsets.UTF_8));
                    FilesystemDurability.forceFile(target);
                    FilesystemDurability.forceDirectoryTree(target.getParent(), sessionDir);
                }
                failIfCancelled(cancelled);
                claim = acquireClaim(repositoryId);
                if (claim == null) {
                    deleteRecursively(sessionDir);
                    if (attempt + 1 < MAX_CLAIM_ATTEMPTS) {
                        backoff();
                    }
                    continue;
                }
                try {
                    boolean hasNewEntries = checkConditional(repositoryId, entries, expectedRevisions);
                    failIfCancelled(cancelled);
                    if (hasNewEntries) {
                        long sessionId = nextCommittedSessionId(repositoryId);
                        Path committedDir = stagedDir(repositoryId, sessionId);
                        Files.move(sessionDir, committedDir, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                        sessionDir = committedDir;
                        FilesystemDurability.forceDirectory(sessionDir.getParent());
                        commitMarker = commitMarker(repositoryId, sessionId);
                        Files.createFile(commitMarker);
                        // The marker is the visibility boundary; from this point on
                        // cancellation must not interrupt its durability boundary.
                        committed = true;
                        FilesystemDurability.forceFileUninterruptibly(commitMarker);
                        FilesystemDurability.forceDirectoryUninterruptibly(commitMarker.getParent());
                    } else {
                        deleteRecursively(sessionDir);
                    }
                } finally {
                    claim.close();
                }
                return;
            } catch (IOException | RuntimeException failure) {
                if (!committed) {
                    deleteRecursively(sessionDir);
                    if (commitMarker != null) {
                        Files.deleteIfExists(commitMarker);
                    }
                    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                        return;
                    }
                }
                throw failure;
            }
        }
        // The commit claim stayed contended for too long; report the publication
        // as stale (409) rather than committing alongside another writer.
        throw stale(entries.get(0).path());
    }

    private void failIfCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("reference publication cancelled before commit");
        }
    }

    private void backoff() {
        try {
            Thread.sleep(CLAIM_BACKOFF_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Acquires a persistent per-Repository lock file. The OS lock, unlike mere file
     * existence, is released automatically if its owning process terminates, allowing
     * another already-running Registry instance to continue after a peer crash.
     */
    private RepositoryClaim acquireClaim(String repositoryId) throws IOException {
        Path lockPath = claimFile(repositoryId).toAbsolutePath().normalize();
        ReentrantLock local = PROCESS_CLAIMS.computeIfAbsent(lockPath, ignored -> new ReentrantLock());
        if (!local.tryLock()) {
            return null;
        }
        FileChannel channel = null;
        try {
            channel = FileChannel.open(lockPath, StandardOpenOption.CREATE,
                StandardOpenOption.READ, StandardOpenOption.WRITE);
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException alreadyClaimedInProcess) {
                lock = null;
            }
            if (lock == null) {
                channel.close();
                local.unlock();
                return null;
            }
            return new RepositoryClaim(local, channel, lock);
        } catch (IOException | RuntimeException failure) {
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            local.unlock();
            throw failure;
        }
    }

    /**
     * Conditional single-writer check against every committed session.
     *
     * <p>References accumulate across all committed sessions: publishing a new
     * Native Path must not hide previously committed references, and a
     * conditional check must see every committed binding, not only the latest
     * session. Search committed sessions newest-to-oldest. Rejects with
     * {@link ReferenceExistsException} when a committed session binds a staged
     * Native Path to a different Digest; returns {@code true} when at least one
     * staged entry has no committed binding yet (the publication must commit a
     * new session), and {@code false} when every staged entry already binds an
     * identical Digest (a true idempotent no-op, which must not create a
     * redundant committed session or commit marker).</p>
     */
    private boolean checkConditional(String repositoryId, List<ReferenceEntry> entries,
            Map<NativePath, Optional<Digest>> expectedRevisions) throws IOException {
        List<Long> sessions = committedSessionsDescending(repositoryId);
        boolean hasChanges = false;
        for (ReferenceEntry entry : entries) {
            Digest existing = null;
            for (long sessionId : sessions) {
                Path target = resolveSafely(stagedDir(repositoryId, sessionId), entry.path());
                if (Files.exists(target)) {
                    existing = new Digest(Files.readString(target, StandardCharsets.UTF_8));
                    break;
                }
            }
            if (expectedRevisions.containsKey(entry.path())) {
                if (!expectedRevisions.get(entry.path()).equals(Optional.ofNullable(existing))) {
                    throw stale(entry.path());
                }
            } else if (existing != null && !existing.equals(entry.digest())) {
                // The original publish operation and immutable aliases still
                // reject different content; only an explicit CAS path may move.
                throw stale(entry.path());
            }
            hasChanges |= !Objects.equals(existing, entry.digest());
        }
        return hasChanges;
    }

    @Override
    public Mono<Boolean> remove(String repositoryId, NativePath path) {
        return Mono.fromCallable(() -> removeBlocking(repositoryId, path))
            .subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * Removes the committed bindings of one Native Path under the per-repository
     * commit claim, oldest session first. A reader resolves the newest committed
     * binding first, so deleting oldest-first makes the removal observable only
     * when the newest binding disappears; a termination mid-removal therefore
     * leaves the Native Path resolvable at its newest surviving binding, never
     * absent while an older binding still exists. Session directories and commit
     * markers stay in place (an emptied committed session is still a complete
     * set), so the startup recovery pass has nothing to undo.
     */
    private boolean removeBlocking(String repositoryId, NativePath path) throws IOException {
        // The per-repository claim lives under commits/, which a repository with
        // no committed session does not have yet; create it so a removal can
        // serialize on the same OS lock as publication.
        Files.createDirectories(claimFile(repositoryId).getParent());
        for (int attempt = 0; attempt < MAX_CLAIM_ATTEMPTS; attempt++) {
            RepositoryClaim claim = acquireClaim(repositoryId);
            if (claim == null) {
                if (attempt + 1 < MAX_CLAIM_ATTEMPTS) {
                    backoff();
                }
                continue;
            }
            boolean removed = false;
            try {
                List<Long> sessions = committedSessionsDescending(repositoryId);
                for (int index = sessions.size() - 1; index >= 0; index--) {
                    Path target = resolveSafely(stagedDir(repositoryId, sessions.get(index)), path);
                    if (Files.isRegularFile(target)) {
                        Files.deleteIfExists(target);
                        removed = true;
                    }
                }
            } finally {
                claim.close();
            }
            return removed;
        }
        throw contendedRemoval(path);
    }

    private static final class RepositoryClaim implements AutoCloseable {
        private final ReentrantLock processLock;
        private final FileChannel channel;
        private final FileLock fileLock;
        private boolean closed;

        private RepositoryClaim(ReentrantLock processLock, FileChannel channel, FileLock fileLock) {
            this.processLock = processLock;
            this.channel = channel;
            this.fileLock = fileLock;
        }

        @Override
        public synchronized void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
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
                processLock.unlock();
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    private ReferenceExistsException contendedRemoval(NativePath path) {
        return new ReferenceExistsException(
            "the per-repository commit claim stayed contended while removing registry Native Path '" + path
                + "'; removal rejected (409)");
    }

    private ReferenceExistsException stale(NativePath path) {
        return new ReferenceExistsException(
            "a different revision is already published at registry Native Path '" + path
                + "'; publication rejected (409)");
    }

    @Override
    public Mono<Digest> resolve(String repositoryId, NativePath path) {
        return Mono.fromCallable(() -> resolveBlocking(repositoryId, path))
            .subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<List<String>> listNames(String repositoryId, NativePath parent, String after,
            int limit, Predicate<String> acceptedName) {
        return Mono.fromCallable(() -> {
            if (limit < 1 || limit > 1001) {
                throw new IllegalArgumentException("Reference name page size must be between 1 and 1001");
            }
            TreeSet<String> names = new TreeSet<>();
            Path commits = referencesDir.resolve(repositoryId).resolve("commits");
            if (!Files.isDirectory(commits)) {
                return List.<String>of();
            }
            // Directory streams and a bounded top-k set avoid collecting the
            // commit history or all reference names into application memory.
            try (var markers = Files.newDirectoryStream(commits, "*" + COMMIT_SUFFIX)) {
                for (Path marker : markers) {
                    if (!Files.isRegularFile(marker)) {
                        continue;
                    }
                    long sessionId = parseSessionId(marker.getFileName().toString());
                    Path children = resolveSafely(stagedDir(repositoryId, sessionId), parent);
                    if (!Files.isDirectory(children)) {
                        continue;
                    }
                    try (var entries = Files.newDirectoryStream(children)) {
                        for (Path entry : entries) {
                            String name = entry.getFileName().toString();
                            if (Files.isRegularFile(entry) && name.compareTo(after) > 0 && acceptedName.test(name)) {
                                names.add(name);
                                if (names.size() > limit) {
                                    names.pollLast();
                                }
                            }
                        }
                    }
                }
            }
            return List.copyOf(names);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private Digest resolveBlocking(String repositoryId, NativePath path) throws IOException {
        // References accumulate across all committed sessions: a previously
        // committed Native Path remains resolvable after later publications.
        // Return the Digest from the newest committed session that binds path.
        List<Long> sessions = committedSessionsDescending(repositoryId);
        for (long sessionId : sessions) {
            Path target = resolveSafely(stagedDir(repositoryId, sessionId), path);
            if (Files.exists(target)) {
                String hex = new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
                return new Digest(hex);
            }
        }
        return null; // no committed binding for this Native Path
    }

    /**
     * Returns the ids of all committed sessions, newest first. References
     * accumulate across sessions, so resolution and conditional checks must
     * consider every committed session, not only the latest.
     */
    private List<Long> committedSessionsDescending(String repositoryId) throws IOException {
        Path commitsDir = referencesDir.resolve(repositoryId).resolve("commits");
        if (!Files.isDirectory(commitsDir)) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>();
        try (Stream<Path> files = Files.list(commitsDir)) {
            List<Path> markers = files.filter(Files::isRegularFile).toList();
            for (Path marker : markers) {
                String name = marker.getFileName().toString();
                if (name.endsWith(COMMIT_SUFFIX)) {
                    ids.add(parseSessionId(name));
                }
            }
        }
        ids.sort((a, b) -> Long.compare(b, a)); // newest first
        return ids;
    }

    /**
     * Recovery pass (startup): removes any staged/partial set that has no commit
     * marker, drops any orphan commit marker whose staged set is absent, and
     * removes an orphan commit claim left by a terminated writer.
     */
    private void recoverBlocking() throws IOException {
        if (!Files.isDirectory(referencesDir)) {
            return;
        }
        try (Stream<Path> repos = Files.list(referencesDir)) {
            List<Path> repoDirs = repos.filter(Files::isDirectory).toList();
            for (Path repoDir : repoDirs) {
                recoverRepository(repoDir);
            }
        }
    }

    private void recoverRepository(Path repoDir) throws IOException {
        Path stagingDir = repoDir.resolve("staging");
        if (Files.isDirectory(stagingDir)) {
            try (Stream<Path> sessions = Files.list(stagingDir)) {
                List<Path> sessionDirs = sessions.filter(Files::isDirectory).toList();
                for (Path sessionDir : sessionDirs) {
                    String name = sessionDir.getFileName().toString();
                    if (name.startsWith(PENDING_PREFIX)) {
                        deleteRecursively(sessionDir);
                    } else if (name.matches("[0-9]+")) {
                        long id = Long.parseLong(name);
                        if (!Files.exists(commitMarker(repoDir, id))) {
                            deleteRecursively(sessionDir);
                        }
                    }
                }
            }
        }
        Path commitsDir = repoDir.resolve("commits");
        if (Files.isDirectory(commitsDir)) {
            try (Stream<Path> markers = Files.list(commitsDir)) {
                List<Path> markerFiles = markers.filter(Files::isRegularFile).toList();
                for (Path marker : markerFiles) {
                    String name = marker.getFileName().toString();
                    if (name.endsWith(COMMIT_SUFFIX)) {
                        long id = parseSessionId(name);
                        if (!Files.isDirectory(stagedDir(repoDir, id))) {
                            Files.deleteIfExists(marker);
                        }
                    } else if (name.equals(CLAIM_FILE)) {
                        // Startup recovery runs only while holding the exclusive
                        // store lock, so no live Registry instance can own this claim.
                        Files.deleteIfExists(marker);
                    }
                }
            }
        }
    }

    /** Reserves a private staging directory; ordering is assigned only at commit time. */
    private Path reservePendingSessionDir(String repositoryId) throws IOException {
        Path stagingRoot = referencesDir.resolve(repositoryId).resolve("staging");
        Files.createDirectories(stagingRoot);
        FilesystemDurability.forceDirectoryTree(stagingRoot, referencesDir);
        FilesystemDurability.forceDirectory(referencesDir.getParent());
        for (int attempt = 0; attempt < MAX_CLAIM_ATTEMPTS; attempt++) {
            Path candidate = stagingRoot.resolve(PENDING_PREFIX + java.util.UUID.randomUUID());
            try {
                Files.createDirectory(candidate);
                FilesystemDurability.forceDirectory(stagingRoot);
                return candidate;
            } catch (java.nio.file.FileAlreadyExistsException collision) {
                // UUID collision: choose another private staging directory.
            }
        }
        throw new IOException("unable to reserve a unique reference publication session");
    }

    private void ensureRepositoryDirectories(String repositoryId) throws IOException {
        Path commitsDir = referencesDir.resolve(repositoryId).resolve("commits");
        Files.createDirectories(commitsDir);
        FilesystemDurability.forceDirectoryTree(commitsDir, referencesDir);
        FilesystemDurability.forceDirectory(referencesDir.getParent());
    }

    /**
     * The per-repository claim serializes this allocation with every other commit.
     * Therefore marker ids reflect commit order and remain monotonic if the wall clock
     * moves backwards.
     */
    private long nextCommittedSessionId(String repositoryId) throws IOException {
        Path stagingRoot = referencesDir.resolve(repositoryId).resolve("staging");
        if (Files.isDirectory(stagingRoot)) {
            try (Stream<Path> sessions = Files.list(stagingRoot)) {
                for (Path session : sessions.filter(Files::isDirectory).toList()) {
                    String name = session.getFileName().toString();
                    if (name.matches("[0-9]+")) {
                        long id = Long.parseLong(name);
                        if (!Files.exists(commitMarker(repositoryId, id))) {
                            // A peer may have stopped after moving its private staging
                            // directory into sequence position but before creating the
                            // commit marker. The Repository claim makes this cleanup safe.
                            deleteRecursively(session);
                        }
                    }
                }
            }
        }
        long maximum = -1L;
        for (long id : committedSessionsDescending(repositoryId)) {
            maximum = Math.max(maximum, id);
        }
        if (maximum == Long.MAX_VALUE) {
            throw new IOException("reference publication sequence is exhausted");
        }
        return maximum + 1L;
    }

    private long parseSessionId(String name) {
        String base = name;
        if (base.endsWith(COMMIT_SUFFIX)) {
            base = base.substring(0, base.length() - COMMIT_SUFFIX.length());
        }
        return Long.parseLong(base);
    }

    private Path stagedDir(String repositoryId, long sessionId) {
        return referencesDir.resolve(repositoryId).resolve("staging").resolve(Long.toString(sessionId));
    }

    private Path stagedDir(Path repoDir, long sessionId) {
        return repoDir.resolve("staging").resolve(Long.toString(sessionId));
    }

    private Path commitMarker(String repositoryId, long sessionId) {
        return referencesDir.resolve(repositoryId).resolve("commits").resolve(sessionId + COMMIT_SUFFIX);
    }

    private Path commitMarker(Path repoDir, long sessionId) {
        return repoDir.resolve("commits").resolve(sessionId + COMMIT_SUFFIX);
    }

    private Path claimFile(String repositoryId) {
        return referencesDir.resolve(repositoryId).resolve("commits").resolve(CLAIM_FILE);
    }

    private void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> paths = walk.sorted((a, b) -> b.compareTo(a)).toList();
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        }
    }

    /**
     * Resolves segments under {@code root} after normalizing "." and ".." and
     * rejects any segment that would escape the data directory.
     */
    private Path resolveSafely(Path root, NativePath path) {
        Path base = root.toAbsolutePath().normalize();
        Path resolved = base;
        for (String segment : path.segments()) {
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("path segment '" + segment + "' is not allowed");
            }
            resolved = resolved.resolve(segment);
        }
        resolved = resolved.normalize();
        if (!resolved.startsWith(base)) {
            throw new IllegalArgumentException("path escapes the data directory");
        }
        return resolved;
    }
}
