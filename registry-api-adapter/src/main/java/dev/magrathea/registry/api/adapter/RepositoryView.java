package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.Repository;

/**
 * JSON view of a compiled {@link Repository}.
 *
 * <p>Plain wire shape derived from the application-level Repository value; the
 * native path is rendered as a single string, not its segment list.</p>
 */
public record RepositoryView(String id, String kind, String nativePath, boolean mountable) {

    static RepositoryView from(Repository repository) {
        return new RepositoryView(
            repository.id(),
            repository.kind().kindName(),
            repository.nativePath().toString(),
            repository.isMountable());
    }
}
