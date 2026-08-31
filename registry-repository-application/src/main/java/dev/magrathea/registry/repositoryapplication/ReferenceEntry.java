package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.domain.NativePath;

/**
 * One reference entry binding a Native Path to a Blob Digest, published
 * atomically by the {@link ReferenceStore} (REQ-REF-001).
 *
 * <p>This is the application-level pairing of a Native Path to the Digest of the
 * Blob that serves it; the registry-domain {@code RepositoryRef} value carries the
 * same binding as an immutable value.</p>
 */
public record ReferenceEntry(NativePath path, Digest digest) {

    public ReferenceEntry {
        if (path == null) {
            throw new IllegalArgumentException("reference path must not be null");
        }
        if (digest == null) {
            throw new IllegalArgumentException("reference digest must not be null");
        }
    }
}
