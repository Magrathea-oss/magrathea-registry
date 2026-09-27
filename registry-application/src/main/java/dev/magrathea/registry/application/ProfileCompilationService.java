package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Profile;
import dev.magrathea.registry.domain.ProfileKind;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import dev.magrathea.registry.repositoryapplication.ProtocolBehavior;
import dev.magrathea.registry.repositoryapplication.RepositorySigningPolicy;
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
 *       {@link ProfileInheritanceCycleException} and no Repository is instantiated;</li>
 *   <li>a Concrete Profile selects the {@link ProtocolBehavior} carried by its
 *       bundled abstract profile; it cannot add or replace protocol rules;</li>
 *   <li>a Concrete Profile carries an explicit {@link RepositorySigningPolicy}, or
 *       compilation resolves omission to {@link RepositorySigningPolicy#SERVER}.</li>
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
            Map<String, ProfileDocument> byId = indexByProfileId(documents);
            return Flux.fromIterable(documents).map(document -> compileOne(document, byId));
        });
    }

    private ProfileCompilationResult compileOne(ProfileDocument document, Map<String, ProfileDocument> byId) {
        Profile profile = document.profile();
        return switch (profile.kind()) {
            case ProfileKind.Abstract ignored -> new ProfileCompilationResult.ValidatedAbstract(profile);
            case ProfileKind.Concrete ignored -> {
                ProtocolBehavior protocol = resolveProtocol(document, byId, new HashSet<>());
                if (protocol == null) {
                    throw new IllegalArgumentException(
                        "concrete profile '" + profile.id() + "' selects no bundled protocol behavior");
                }
                RepositorySigningPolicy signingPolicy = document.signingPolicy() == null
                    ? RepositorySigningPolicy.SERVER : document.signingPolicy();
                yield new ProfileCompilationResult.InstantiatedRepository(
                    profile,
                    new Repository(profile.id(), profile.repositoryKind(), profile.nativePath(), protocol,
                        signingPolicy, document.upstream(), document.cache()));
            }
        };
    }

    /**
     * Resolves the {@link ProtocolBehavior} a concrete profile selects: protocol
     * rules come only from abstract profiles via inheritance. A concrete profile
     * declaring its own protocol is rejected (it cannot add or replace protocol
     * rules in the MVP); otherwise the first inherited abstract profile's
     * declaration is selected.
     */
    private ProtocolBehavior resolveProtocol(ProfileDocument document, Map<String, ProfileDocument> byId,
            Set<String> visited) {
        // Concrete profiles cannot add or replace protocol rules in the MVP: a
        // concrete profile that declares its own protocol is rejected.
        if (document.profile().kind() instanceof ProfileKind.Concrete && document.protocol() != null) {
            throw new IllegalArgumentException(
                "concrete profile '" + document.profile().id()
                + "' must not declare its own protocol rules; protocol is inherited from an abstract profile");
        }
        // Protocol rules come only from abstract profiles via inheritance.
        if (document.profile().kind() instanceof ProfileKind.Abstract && document.protocol() != null) {
            return document.protocol();
        }
        for (String parent : document.inherits()) {
            ProfileDocument parentDoc = byId.get(parent);
            if (parentDoc != null && visited.add(parent)) {
                ProtocolBehavior protocol = resolveProtocol(parentDoc, byId, visited);
                if (protocol != null) {
                    return protocol;
                }
            }
        }
        return null;
    }

    private Map<String, ProfileDocument> indexByProfileId(List<ProfileDocument> documents) {
        Map<String, ProfileDocument> byId = new HashMap<>();
        for (ProfileDocument document : documents) {
            byId.put(document.profile().id(), document);
        }
        return byId;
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
