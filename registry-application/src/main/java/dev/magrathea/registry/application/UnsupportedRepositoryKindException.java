package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.RepositoryKind;

/**
 * Typed error raised when an artifact operation targets a repository whose kind
 * does not accept the operation (REQ-MVN-001).
 *
 * <p>Only a hosted Repository accepts artifact storage by Native Path; a proxy or
 * group repository rejects the write. The message carries the repository id and
 * kind, not an absolute filesystem path.</p>
 */
public final class UnsupportedRepositoryKindException extends RuntimeException {

    public UnsupportedRepositoryKindException(String repositoryId, RepositoryKind kind) {
        super("repository '" + repositoryId + "' is of kind '" + kind.kindName()
            + "'; artifact storage requires a hosted repository");
    }
}
