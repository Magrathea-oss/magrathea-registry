package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Profile;
import dev.magrathea.registry.domain.ProfileKind;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Application use case for compiling typed profiles (REQ-PRO-001).
 *
 * <p>Compilation separates behavior bundles from repository instances:</p>
 * <ul>
 *   <li>an Abstract Profile is validated but never mounted — it yields a
 *       {@link ProfileCompilationResult.ValidatedAbstract} and no Repository;</li>
 *   <li>a Concrete Profile instantiates a {@link Repository} of its declared
 *       {@code RepositoryKind} at its Native Path — it is mountable;</li>
 *   <li>profile inheritance must be acyclic — a cycle is rejected with a typed
 *       {@link ProfileInheritanceCycleException} and no Repository is instantiated.</li>
 * </ul>
 *
 * <p>This service contains no domain rules (it delegates to the registry-domain
 * {@code Profile} invariants) and performs no wire-format parsing.</p>
 */
public final class ProfileCompilationService {

    /**
     * Compiles the whole profile set: validates acyclicity first, then maps each
     * document to its compilation outcome.
     *
     * @param documents the typed profile documents (with inheritance edges)
     * @return a {@code Flux} of one {@link ProfileCompilationResult} per profile; if
     *         the set contains an inheritance cycle the {@code Flux} signals a typed
     *         {@link ProfileInheritanceCycleException} and yields no Repository
     */
    public Flux<ProfileCompilationResult> compile(List<ProfileDocument> documents) {
        return Flux.defer(() -> {
            validateAcyclic(documents);
            return Flux.fromIterable(documents).map(this::compileOne);
        });
    }

    private ProfileCompilationResult compileOne(ProfileDocument document) {
        Profile profile = document.profile();
        return switch (profile.kind()) {
            case ProfileKind.Abstract ignored -> new ProfileCompilationResult.ValidatedAbstract(profile);
            case ProfileKind.Concrete ignored -> new ProfileCompilationResult.InstantiatedRepository(
                profile,
                new Repository(profile.id(), profile.repositoryKind(), profile.nativePath()));
        };
    }

    private void validateAcyclic(List<ProfileDocument> documents) {
        Map<String, Set<String>> parentsByProfile = new HashMap<>();
        for (ProfileDocument document : documents) {
            parentsByProfile.put(document.profile().id(), new HashSet<>(document.inherits()));
        }
        Map<String, VisitState> state = new HashMap<>();
        for (String id : parentsByProfile.keySet()) {
            if (hasCycle(id, parentsByProfile, state)) {
                throw new ProfileInheritanceCycleException(
                    "inheritance cycle detected in profile set; cycle reaches profile '" + id + "'");
            }
        }
    }

    private boolean hasCycle(String id, Map<String, Set<String>> parentsByProfile, Map<String, VisitState> state) {
        VisitState current = state.get(id);
        if (current != null) {
            return current == VisitState.VISITING;
        }
        state.put(id, VisitState.VISITING);
        for (String parent : parentsByProfile.getOrDefault(id, Set.of())) {
            if (parentsByProfile.containsKey(parent) && hasCycle(parent, parentsByProfile, state)) {
                return true;
            }
        }
        state.put(id, VisitState.DONE);
        return false;
    }

    private enum VisitState { VISITING, DONE }
}
