package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Application port for a small durable reference store that maps a Native Path
 * to a Blob Digest (REQ-REF-001, REQ-MVN-001).
 *
 * <p>A Reference binds a Native Path to a Blob Digest. References become visible
 * only at atomic Publication and the whole set is all-or-nothing even across
 * process termination: the {@code publish} operation stages every reference of
 * the set into a transient upload session and commits the whole set with a single
 * atomic claim (a commit marker), so a reader serves a reference set only when
 * its commit marker is present and a partially staged set is never observable.
 * Re-publishing an identical Digest at an existing Native Path is idempotent
 * (no-op success); a stale/different revision is rejected with
 * {@link ReferenceExistsException}.</p>
 *
 * <p>This is an application boundary; the durable filesystem details are
 * delegated to the infrastructure adapter. No domain rules live here.</p>
 */
public interface ReferenceStore {

    /**
     * Atomically publishes the given references (Native Path to Blob Digest) for
     * a repository, all-or-nothing.
     *
     * <p>The set is staged into a per-session staging directory and committed with
     * a single atomic claim (a commit marker created with CREATE_NEW); if a
     * staged Native Path already binds a different Digest in the latest committed
     * session the publication is rejected and none of the references become
     * visible. Concurrent writers of identical content all succeed; a
     * publication whose staged content differs from the latest committed
     * revision is rejected. A cancellation observed before the commit marker is
     * created removes the uncommitted staging session; marker creation is the
     * point of no return and a committed publication is not rolled back.</p>
     *
     * @param repositoryId the repository id (the reference store partition)
     * @param entries      the references to publish, in order
     * @return a {@code Mono} completing when all references are published (0..1);
     *         errors with {@link ReferenceExistsException} on a stale/different
     *         revision
     */
    Mono<Void> publish(String repositoryId, List<ReferenceEntry> entries);

    /**
     * Atomically publishes a set while comparing one mutable path with the
     * expected content revision (empty means absent). All other paths retain
     * create-or-identical semantics. A mismatch rejects the entire set with
     * ReferenceExistsException; this is current-state CAS, not event sourcing.
     */
    Mono<Void> publishConditional(String repositoryId, List<ReferenceEntry> entries,
        NativePath conditionalPath, Optional<Digest> expectedRevision);

    /**
     * Resolves the Native Path to its Blob Digest for a repository.
     *
     * @param repositoryId the repository id
     * @param path         the Native Path to resolve
     * @return a {@code Mono} resolving to the Digest, or completing empty (0..1)
     *         when no Reference exists at the Native Path
     */
    Mono<Digest> resolve(String repositoryId, NativePath path);

    /**
     * Returns a bounded, lexically ordered page of directly published child names.
     * Selection precedes the bound; the application-owned predicate must be pure
     * and nonblocking. Implementations must not materialize every stored name.
     * The page is a 0..1 projection, not an unbounded result stream.
     */
    Mono<List<String>> listNames(String repositoryId, NativePath parent, String after,
        int limit, Predicate<String> acceptedName);

    /**
     * Removes every committed binding of a Native Path for a repository.
     *
     * <p>Removal is a current-state mutation of the reference set, not a new
     * immutable publication: it erases the committed bindings oldest session
     * first, so a reader keeps serving the newest surviving binding until the
     * removal completes and a termination mid-removal leaves the Native Path
     * resolvable at its newest surviving binding. A partially staged set is
     * never observable and no partial removal is ever served as absent. Writers
     * serialize on the same per-repository commit claim as publication, so a
     * removal never interleaves with a concurrent publication of the same
     * Native Path.</p>
     *
     * @param repositoryId the repository id (the reference store partition)
     * @param path         the Native Path whose committed bindings are removed
     * @return a {@code Mono} resolving to {@code true} when a committed binding
     *         existed and was removed, and {@code false} when none existed (0..1);
     *         errors with {@link ReferenceExistsException} when the per-repository
     *         claim stays contended for too long
     */
    Mono<Boolean> remove(String repositoryId, NativePath path);
}
