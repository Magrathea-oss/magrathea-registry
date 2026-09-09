package dev.magrathea.registry.domain;

/**
 * Identifies the upstream repository from which artifacts are fetched.
 *
 * <p>An {@code Upstream} is an immutable value object: the URL is validated at
 * construction and may never be null, empty, or blank. Equality and hashing are
 * deterministic and based solely on the canonical URL.
 */
public record Upstream(String url) {

    public Upstream {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Upstream URL must be non-blank");
        }
    }
}
