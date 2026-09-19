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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Infrastructure adapter implementing the {@link ReferenceStore} port as a
 * small durable reference store on the filesystem (REQ-REF-001, REQ-MVN-001).
 *
 * <p>References bind a Native Path to a Blob Digest and live under a
 * configurable data directory ({@code registry-data}/references/{repository}).
 * Publication is all-or-nothing even across process termination, using a
 * commit-marker design consistent with the baseline "transient upload
 * sessions": every reference of the set is first staged into a per-session
 * staging directory, then the whole set is committed with a single atomic
 * claim — a commit marker file created with {@code Files.createFile}
 * (CREATE_NEW). A reader only serves a reference set when its commit marker is
 * present, so a partially staged set (e.g. artifact staged but checksum sidecar
 * or A-level metadata not yet) is never observable, and a termination between
 * staging and commit leaves no visible partial state. A recovery pass removes
 * any staged/partial set that has no commit marker.</p>
 *
 * <p>Publication is conditional and single-writer safe. Writers serialize on a
 * per-repository commit claim ({@code commits/claim}, CREATE_NEW) so that
 * concurrent writers cannot both commit different content to the same Native
 * Path (no last-wins): a publication is rejected with
 * {@link ReferenceExistsException} (409 Conflict) when the latest committed
 * session already binds a staged Native Path to a different Digest, and
 * re-publishing an identical Digest at an existing Native Path is idempotent
 * (a no-op success). The blocking filesystem calls are isolated on a dedicated
 * scheduler.</p>
 */
public final class FilesystemReferenceStore implements ReferenceStore {

    private static final String COMMIT_SUFFIX = ".commit";
    private static final String CLAIM_FILE = "claim";
    private static final int MAX_CLAIM_ATTEMPTS = 64;
    private static final long CLAIM_BACKOFF_MILLIS = 2L;
    private static final AtomicLong SESSION_SEQUENCE = new AtomicLong();

    private final Path referencesDir;

    public FilesystemReferenceStore(Path dataDir) {
        this.referencesDir = Objects.requireNonNull(dataDir, "dataDir").resolve("references");
        recoverBlocking();
    }

    @Override
    public Mono<Void> publish(String repositoryId, List<ReferenceEntry> entries) {
        return Mono.fromCallable(() -> {
            publishBlocking(repositoryId, entries, Map.of());
            return (Void) null;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<Void> publishConditional(String repositoryId, List<ReferenceEntry> entries,
            NativePath conditionalPath, Optional<Digest> expectedRevision) {
        List<ReferenceEntry> publication = List.copyOf(entries);
        return Mono.fromCallable(() -> {
            if (publication.stream().noneMatch(entry -> entry.path().equals(conditionalPath))) {
                throw new IllegalArgumentException("The conditional path must belong to the publication");
            }
            publishBlocking(repositoryId, publication, Map.of(conditionalPath, expectedRevision));
            return (Void) null;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private void publishBlocking(String repositoryId, List<ReferenceEntry> entries,
            Map<NativePath, Optional<Digest>> expectedRevisions) throws IOException {
        // Writers serialize on a per-repository commit claim so a conditional
        // check always runs against a stable latest committed set (no last-wins).
        for (int attempt = 0; attempt < MAX_CLAIM_ATTEMPTS; attempt++) {
            long sessionId = nextSessionId();
            Path sessionDir = stagedDir(repositoryId, sessionId);
            Path commitMarker = commitMarker(repositoryId, sessionId);
            Files.createDirectories(sessionDir.getParent());
            Files.createDirectories(sessionDir);
            Files.createDirectories(commitMarker.getParent());
            boolean claimed = false;
            try {
                // Stage every reference of the set into the session staging dir.
                // No staged file is visible yet: a reader serves a set only when
                // its commit marker exists.
                for (ReferenceEntry entry : entries) {
                    Path target = resolveSafely(sessionDir, entry.path());
                    Files.createDirectories(target.getParent());
                    Files.write(target, entry.digest().hex().getBytes(StandardCharsets.UTF_8));
                }
                if (!acquireClaim(repositoryId)) {
                    // Another writer holds the commit claim; it will release it
                    // after committing. Retry the whole publication so the
                    // conditional check below always runs under the claim.
                    deleteRecursively(sessionDir);
                    if (attempt + 1 < MAX_CLAIM_ATTEMPTS) {
                        backoff();
                    }
                    continue;
                }
                claimed = true;
                boolean hasNewEntries;
                try {
                    // Conditional single-writer check: reject (409) if any
                    // committed session already binds a staged Native Path to a
                    // different Digest; returns true only when at least one
                    // staged entry still has no committed binding (a new
                    // reference that must become visible).
                    hasNewEntries = checkConditional(repositoryId, entries, expectedRevisions);
                    if (hasNewEntries) {
                        // Single atomic claim: CREATE_NEW commit marker. Once
                        // it exists the whole staged set is visible; a reader
                        // serves it only when the marker is present, so a
                        // partial staged set is never observable.
                        Files.createFile(commitMarker);
                    } else {
                        // True idempotent no-op: every staged entry already
                        // binds an identical Digest in a committed session.
                        // Creating another committed session/commit marker
                        // would be a redundant publication; the stored
                        // reference must not change. Remove this transient
                        // staging set (it has no marker, so it was never
                        // observable to readers).
                        deleteRecursively(sessionDir);
                    }
                } finally {
                    // Release the commit claim so the next writer can proceed.
                    Files.deleteIfExists(claimFile(repositoryId));
                }
                return;
            } catch (IOException | RuntimeException failure) {
                // A staged set without a commit marker is never visible; remove it
                // (no orphan artifact/sidecar) and drop any marker we created.
                deleteRecursively(sessionDir);
                Files.deleteIfExists(commitMarker);
                if (claimed) {
                    Files.deleteIfExists(claimFile(repositoryId));
                }
                throw failure;
            }
        }
        // The commit claim stayed contended for too long; report the publication
        // as stale (409) rather than committing alongside another writer.
        throw stale(entries.get(0).path());
    }

    private void backoff() {
        try {
            Thread.sleep(CLAIM_BACKOFF_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Acquires the per-repository commit claim with CREATE_NEW; returns
     * {@code true} only when this writer wins the single atomic claim.
     */
    private boolean acquireClaim(String repositoryId) throws IOException {
        try {
            Files.createFile(claimFile(repositoryId));
            return true;
        } catch (java.nio.file.FileAlreadyExistsException contended) {
            return false;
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
        // serialize on the same claim as publication.
        Files.createDirectories(claimFile(repositoryId).getParent());
        for (int attempt = 0; attempt < MAX_CLAIM_ATTEMPTS; attempt++) {
            if (!acquireClaim(repositoryId)) {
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
                Files.deleteIfExists(claimFile(repositoryId));
            }
            return removed;
        }
        throw contendedRemoval(path);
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
    private void recoverBlocking() {
        if (!Files.isDirectory(referencesDir)) {
            return;
        }
        try (Stream<Path> repos = Files.list(referencesDir)) {
            List<Path> repoDirs = repos.filter(Files::isDirectory).toList();
            for (Path repoDir : repoDirs) {
                recoverRepository(repoDir);
            }
        } catch (IOException e) {
            // Recovery is best-effort; a failure must not take the store down.
        }
    }

    private void recoverRepository(Path repoDir) throws IOException {
        Path stagingDir = repoDir.resolve("staging");
        if (Files.isDirectory(stagingDir)) {
            try (Stream<Path> sessions = Files.list(stagingDir)) {
                List<Path> sessionDirs = sessions.filter(Files::isDirectory).toList();
                for (Path sessionDir : sessionDirs) {
                    long id = parseSessionId(sessionDir.getFileName().toString());
                    if (!Files.exists(commitMarker(repoDir, id))) {
                        deleteRecursively(sessionDir);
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
                        // An orphan claim means a writer terminated mid-commit;
                        // its staged set has no marker and is removed above.
                        Files.deleteIfExists(marker);
                    }
                }
            }
        }
    }

    /**
     * Generates a monotonically increasing, unique session id: the current time
     * shifted left plus a per-process sequence to disambiguate concurrent
     * writers in the same millisecond.
     */
    private long nextSessionId() {
        long millis = System.currentTimeMillis();
        long seq = SESSION_SEQUENCE.getAndIncrement() & 0xFFF;
        return (millis << 12) | seq;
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
