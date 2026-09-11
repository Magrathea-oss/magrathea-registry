package dev.magrathea.registry.application;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Application-level upload-session store for the content-addressed Registry V2
 * blob upload flow (REQ-CAS-V2).
 *
 * <p>A blob upload is a multi-request sequence: POST starts a session, PATCH
 * appends chunks, PUT commits the accumulated bytes as an immutable Blob. This
 * store holds the in-flight session (repository, image path, accumulated bytes)
 * across those requests. It is application orchestration state, not a domain
 * aggregate: the domain remains immutable and content-addressed, and the
 * committed Blob is stored once via the {@link BlobStore} port. Sessions are
 * removed on commit or cancel, so the store is bounded by in-flight uploads.</p>
 *
 * <p>This is application state, deliberately kept out of the adapter (thin
 * adapter rule) and out of the domain (domain purity).</p>
 */
public final class RegistryV2UploadSessionStore {

    /** A session: repository, image path, and accumulated bytes. */
    public record Session(String repositoryId, String imagePath, byte[] bytes) { }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    /**
     * Opens a new upload session for the given repository and image path.
     *
     * @param repositoryId the mounted repository id
     * @param imagePath    the image path within the repository
     * @return the upload session id (opaque, used by PATCH/PUT)
     */
    public String start(String repositoryId, String imagePath) {
        String id = UUID.randomUUID().toString();
        sessions.put(id, new Session(repositoryId, imagePath, new byte[0]));
        return id;
    }

    /**
     * Appends a chunk to the session and returns the new accumulated offset.
     *
     * @param id    the upload session id
     * @param chunk the chunk bytes
     * @return the accumulated byte count after the append
     * @throws IllegalArgumentException when the session is unknown
     */
    public int append(String id, byte[] chunk) {
        Session session = require(id);
        byte[] current = session.bytes();
        byte[] merged = new byte[current.length + chunk.length];
        System.arraycopy(current, 0, merged, 0, current.length);
        System.arraycopy(chunk, 0, merged, current.length, chunk.length);
        sessions.put(id, new Session(session.repositoryId(), session.imagePath(), merged));
        return merged.length;
    }

    /**
     * Removes and returns the session (its accumulated bytes) on commit.
     *
     * @param id the upload session id
     * @return the session
     * @throws IllegalArgumentException when the session is unknown
     */
    public Session take(String id) {
        Session session = sessions.remove(id);
        if (session == null) {
            throw new IllegalArgumentException("unknown upload session " + id);
        }
        return session;
    }

    /** Cancels (removes) a session without committing it. */
    public void cancel(String id) {
        sessions.remove(id);
    }

    private Session require(String id) {
        Session session = sessions.get(id);
        if (session == null) {
            throw new IllegalArgumentException("unknown upload session " + id);
        }
        return session;
    }
}
