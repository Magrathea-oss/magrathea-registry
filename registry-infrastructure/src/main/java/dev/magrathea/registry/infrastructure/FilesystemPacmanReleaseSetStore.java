package dev.magrathea.registry.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.repositoryapplication.BlobStore;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import dev.magrathea.registry.repositoryapplication.PacmanCurrentRelease;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSet;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSetStore;
import dev.magrathea.registry.repositoryapplication.PacmanReleaseSetStoreException;
import dev.magrathea.registry.repositoryapplication.ReferenceEntry;
import dev.magrathea.registry.repositoryapplication.ReferenceStore;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Filesystem-independent release-set adapter over immutable Blobs and atomic References. */
public final class FilesystemPacmanReleaseSetStore implements PacmanReleaseSetStore {

    private static final NativePath CURRENT_POINTER = new NativePath(
        List.of("pacman", "current-release.json"));

    private final BlobStore blobs;
    private final ReferenceStore references;
    private final DigestCalculator digests;
    private final ObjectMapper objectMapper;
    private final int maximumDocumentBytes;

    public FilesystemPacmanReleaseSetStore(BlobStore blobs, ReferenceStore references,
            DigestCalculator digests, ObjectMapper objectMapper, int maximumDocumentBytes) {
        this.blobs = Objects.requireNonNull(blobs, "blobs");
        this.references = Objects.requireNonNull(references, "references");
        this.digests = Objects.requireNonNull(digests, "digests");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        if (maximumDocumentBytes < 1) {
            throw new IllegalArgumentException("maximum release-set document size must be positive");
        }
        this.maximumDocumentBytes = maximumDocumentBytes;
    }

    @Override
    public Mono<Optional<PacmanCurrentRelease>> current(String repositoryId) {
        return references.resolve(repositoryId, CURRENT_POINTER)
            .flatMap(revision -> readDocument(repositoryId, revision)
                .switchIfEmpty(Mono.error(corrupt(repositoryId, "current release document is absent")))
                .map(releaseSet -> {
                    verifyRepository(repositoryId, releaseSet);
                    return Optional.of(new PacmanCurrentRelease(revision, releaseSet));
                }))
            .defaultIfEmpty(Optional.empty());
    }

    @Override
    public Mono<Optional<PacmanReleaseSet>> readRevision(String repositoryId, Digest revision) {
        Objects.requireNonNull(revision, "revision");
        return readDocument(repositoryId, revision)
            .map(releaseSet -> {
                verifyRepository(repositoryId, releaseSet);
                return Optional.of(releaseSet);
            })
            .defaultIfEmpty(Optional.empty());
    }

    @Override
    public Mono<Digest> publishConditional(String repositoryId, Optional<Digest> expectedRevision,
            PacmanReleaseSet releaseSet) {
        Objects.requireNonNull(expectedRevision, "expectedRevision");
        Objects.requireNonNull(releaseSet, "releaseSet");
        if (!releaseSet.repositoryId().equals(repositoryId)
                || !releaseSet.parentRevision().equals(expectedRevision)) {
            return Mono.error(corrupt(repositoryId,
                "release-set identity or parent revision does not match the publication request"));
        }
        return Mono.fromCallable(() -> serialize(repositoryId, releaseSet))
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(document -> digests.compute(document)
                .flatMap(revision -> blobs.store(revision, document)
                    .then(references.publishConditional(repositoryId,
                        List.of(new ReferenceEntry(CURRENT_POINTER, revision)),
                        CURRENT_POINTER, expectedRevision))
                    .thenReturn(revision)));
    }

    private Mono<PacmanReleaseSet> readDocument(String repositoryId, Digest revision) {
        return blobs.size(revision)
            .flatMap(size -> {
                if (size > maximumDocumentBytes) {
                    return Mono.error(corrupt(repositoryId,
                        "release-set document exceeds its configured bound"));
                }
                return blobs.read(revision)
                    .switchIfEmpty(Mono.error(corrupt(repositoryId,
                        "release-set Blob disappeared after size resolution")))
                    .flatMap(document -> digests.compute(document)
                        .flatMap(actual -> {
                            if (!actual.equals(revision)) {
                                return Mono.error(corrupt(repositoryId,
                                    "release-set Blob digest does not match its immutable address"));
                            }
                            return Mono.fromCallable(() -> deserialize(repositoryId, document))
                                .subscribeOn(Schedulers.boundedElastic());
                        }));
            });
    }

    private byte[] serialize(String repositoryId, PacmanReleaseSet releaseSet) {
        try {
            LimitedOutputStream output = new LimitedOutputStream(maximumDocumentBytes);
            objectMapper.writeValue(output, releaseSet);
            return output.toByteArray();
        } catch (IOException | RuntimeException failure) {
            throw corrupt(repositoryId, "release-set document could not be serialized", failure);
        }
    }

    private PacmanReleaseSet deserialize(String repositoryId, byte[] document) {
        try {
            return objectMapper.readValue(document, PacmanReleaseSet.class);
        } catch (IOException | RuntimeException failure) {
            throw corrupt(repositoryId, "release-set document is corrupt", failure);
        }
    }

    private void verifyRepository(String repositoryId, PacmanReleaseSet releaseSet) {
        if (!releaseSet.repositoryId().equals(repositoryId)) {
            throw corrupt(repositoryId, "release-set document belongs to another Repository");
        }
    }

    private PacmanReleaseSetStoreException corrupt(String repositoryId, String message) {
        return new PacmanReleaseSetStoreException(repositoryId,
            "Pacman release-set storage is unavailable for Repository '" + repositoryId + "': " + message);
    }

    private PacmanReleaseSetStoreException corrupt(String repositoryId, String message, Throwable cause) {
        return new PacmanReleaseSetStoreException(repositoryId,
            "Pacman release-set storage is unavailable for Repository '" + repositoryId + "': " + message,
            cause);
    }

    private static final class LimitedOutputStream extends OutputStream {
        private final int maximumBytes;
        private final ByteArrayOutputStream output;
        private int written;

        private LimitedOutputStream(int maximumBytes) {
            this.maximumBytes = maximumBytes;
            this.output = new ByteArrayOutputStream(Math.min(maximumBytes, 16 * 1024));
        }

        @Override
        public void write(int value) throws IOException {
            requireCapacity(1);
            output.write(value);
            written++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            requireCapacity(length);
            output.write(bytes, offset, length);
            written += length;
        }

        private void requireCapacity(int additional) throws IOException {
            if (additional > maximumBytes - written) {
                throw new IOException("release-set document exceeds its configured bound");
            }
        }

        private byte[] toByteArray() {
            return output.toByteArray();
        }
    }
}
