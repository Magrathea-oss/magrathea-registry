package dev.magrathea.registry.domain;

/**
 * Identifies a cache repository from which artifacts are served.
 *
 * <p>A {@code Cache} is an immutable value object: the name is validated at
 * construction and may never be null, empty, or blank. Equality and hashing are
 * deterministic and based solely on the canonical name.
 */
public record Cache(String name) {

    public Cache {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Cache name must be non-blank");
        }
    }
}
