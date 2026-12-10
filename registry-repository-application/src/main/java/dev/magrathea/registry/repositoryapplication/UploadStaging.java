package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Set;

/**
 * Application port for transiently staging streamed upload content (REQ-OCI-001,
 * REQ-PAC-001).
 *
 * <p>An OCI Upload Session accumulates content across requests, while a server-managed
 * Pacman publication must replay one bounded request to inspection, signing and storage
 * collaborators. In both cases accepted bytes must live outside request memory. The
 * caller hands over a stream, can observe its accumulated size, and reads it back as a
 * cold stream in bounded buffers. The port is technology-neutral: it names no file, no
 * database and no scheduler, and it holds no protocol rule. Session ownership and the
 * lifecycle of each opaque staged resource stay with the application.</p>
 *
 * <p>Staged content is transient. It is not a published Blob, it is addressed by the
 * opaque session id rather than by content, and {@link #sweep(Duration, Set)} reclaims the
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
     * Reclaims staged resources that have not been touched within {@code idle},
     * excluding sessions currently claimed by an in-flight operation. Returns the
     * identifiers actually reclaimed so the application can discard their in-memory
     * protocol state as well as their staged bytes.
     *
     * @param idle the idle window a staged resource must exceed to be reclaimed
     * @param protectedSessions session ids that must not be swept
     * @return the ids whose staged resources were reclaimed
     */
    Set<String> sweep(Duration idle, Set<String> protectedSessions);
}
