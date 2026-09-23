package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.time.Duration;

/**
 * Application port for staging the content an Upload Session has accepted
 * (REQ-OCI-001).
 *
 * <p>An Upload Session accumulates content across one or more requests before it is
 * committed, so the accepted bytes must live somewhere between them. This port keeps
 * them outside request memory: the caller hands over a chunk or a stream and gets back
 * the accumulated size, and the committed content is read back as a cold stream in
 * bounded buffers. The port is technology-neutral: it names no file, no database and no
 * scheduler, and it holds no protocol rule — which session owns which staged resource,
 * and when a session is unknown, stale or consuming, stays with the application.</p>
 *
 * <p>Staged content is transient. It is not a published Blob, it is addressed by the
 * opaque session id rather than by content, and {@link #sweep(Duration)} reclaims the
 * staged bytes of sessions that were abandoned. A staged resource that no longer exists
 * is reported by {@link StagedUploadNotFoundException}, which is how the application
 * learns that a session it still knows about has already lost its content.</p>
 */
public interface UploadStaging {

    /**
     * Creates the empty staged resource a new Upload Session owns.
     *
     * @param sessionId the opaque session id that owns the resource
     */
    void create(String sessionId);

    /**
     * Appends an already-materialized chunk to the staged content.
     *
     * @param sessionId the owning session id
     * @param chunk     the accepted bytes
     */
    void append(String sessionId, byte[] chunk);

    /**
     * Appends a streamed chunk to the staged content without materializing it.
     *
     * @param sessionId the owning session id
     * @param body      a cold {@code Flux} of byte buffers (0..N)
     * @return a {@code Mono} completing when the stream is fully staged (0..1)
     */
    Mono<Void> appendStream(String sessionId, Flux<ByteBuffer> body);

    /**
     * Reports the accumulated size of the staged content.
     *
     * @param sessionId the owning session id
     * @return the staged byte count
     * @throws StagedUploadNotFoundException when no staged resource exists for the session
     */
    long size(String sessionId);

    /**
     * Drops the staged content beyond {@code length}, which is how a rejected final
     * chunk is rolled back without discarding the accepted prefix.
     *
     * @param sessionId the owning session id
     * @param length    the byte count to keep
     */
    void truncate(String sessionId, long length);

    /**
     * Removes the staged resource of a session, which is how a published, cancelled or
     * capacity-rejected session releases its staged bytes.
     *
     * @param sessionId the owning session id
     */
    void discard(String sessionId);

    /**
     * Streams the staged content in bounded buffers.
     *
     * @param sessionId the owning session id
     * @return a cold {@code Flux} of byte buffers (0..N)
     */
    Flux<ByteBuffer> content(String sessionId);

    /**
     * Reclaims the staged bytes of sessions that have not been touched within
     * {@code idle}, so an abandoned Upload Session does not accumulate content.
     *
     * @param idle the idle window a staged resource must exceed to be reclaimed
     */
    void sweep(Duration idle);
}
