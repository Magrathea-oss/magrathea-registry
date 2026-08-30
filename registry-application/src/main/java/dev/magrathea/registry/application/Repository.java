package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.RepositoryKind;

/**
 * A Repository instantiated from a compiled Concrete Profile.
 *
 * <p>This is an application-level value representing the compilation outcome, not a
 * domain aggregate; a full Repository aggregate is a follow-up for {@code spec-driven}.
 * A Repository produced by compiling a Concrete Profile is mountable (REQ-PRO-001
 * scenario 2).</p>
 */
public record Repository(String id, RepositoryKind kind, NativePath nativePath) {

    public Repository {
        if (id == null) {
            throw new IllegalArgumentException("repository id must not be null");
        }
        if (kind == null) {
            throw new IllegalArgumentException("repository kind must not be null");
        }
        if (nativePath == null) {
            throw new IllegalArgumentException("repository native path must not be null");
        }
    }

    /**
     * A Repository is only ever instantiated from a Concrete Profile, which is always
     * mountable; abstract behavior bundles are never mounted.
     *
     * @return {@code true} (concrete-compiled repositories are mountable)
     */
    public boolean isMountable() {
        return true;
    }
}
