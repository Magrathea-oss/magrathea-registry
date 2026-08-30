package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.ProfileCompilationResult;

import java.util.ArrayList;
import java.util.List;

/**
 * Successful JSON response body for {@code POST /profiles/compile}.
 *
 * <p>Carries one {@link CompiledProfile} per compiled profile, ordered as the
 * request; each reflects validated-abstract vs instantiated-repository.</p>
 */
public record CompileResponse(List<CompiledProfile> profiles) {

    public CompileResponse {
        profiles = List.copyOf(profiles);
    }

    static CompileResponse from(List<ProfileCompilationResult> results) {
        List<CompiledProfile> compiled = new ArrayList<>(results.size());
        for (ProfileCompilationResult result : results) {
            compiled.add(CompiledProfile.from(result));
        }
        return new CompileResponse(compiled);
    }
}
