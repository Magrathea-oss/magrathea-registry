package dev.magrathea.registry.application;

import dev.magrathea.registry.domain.Profile;

/**
 * Outcome of compiling one {@code Profile}.
 *
 * <ul>
 *   <li>{@link ValidatedAbstract} — an Abstract Profile is a validated behavior bundle
 *       and is never mounted as a Repository.</li>
 *   <li>{@link InstantiatedRepository} — a Concrete Profile instantiates a Repository
 *       at its Native Path and is mountable.</li>
 * </ul>
 */
public sealed interface ProfileCompilationResult
        permits ProfileCompilationResult.ValidatedAbstract, ProfileCompilationResult.InstantiatedRepository {

    record ValidatedAbstract(Profile profile) implements ProfileCompilationResult { }

    record InstantiatedRepository(Profile profile, Repository repository) implements ProfileCompilationResult { }
}
