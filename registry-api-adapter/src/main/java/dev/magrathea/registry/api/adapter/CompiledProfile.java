package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.ProfileCompilationResult;

/**
 * JSON view of one {@link ProfileCompilationResult}.
 *
 * <p>Maps the sealed compilation outcome to a plain wire shape: an Abstract
 * Profile is {@code VALIDATED_ABSTRACT} with no {@code repository}, a Concrete
 * Profile is {@code INSTANTIATED_REPOSITORY} with a {@link RepositoryView}.</p>
 */
public record CompiledProfile(String id, String kind, String status, RepositoryView repository) {

    static CompiledProfile from(ProfileCompilationResult result) {
        return switch (result) {
            case ProfileCompilationResult.ValidatedAbstract va ->
                new CompiledProfile(va.profile().id(), "abstract", "VALIDATED_ABSTRACT", null);
            case ProfileCompilationResult.InstantiatedRepository ir ->
                new CompiledProfile(
                    ir.profile().id(),
                    "concrete",
                    "INSTANTIATED_REPOSITORY",
                    RepositoryView.from(ir.repository()));
        };
    }
}
