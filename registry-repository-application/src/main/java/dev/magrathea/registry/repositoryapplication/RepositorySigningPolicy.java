package dev.magrathea.registry.repositoryapplication;

/**
 * Signing policy carried by a concrete Repository profile.
 *
 * <p>This is an immutable application configuration value, not private key material.
 * {@link #SERVER} is the fail-closed default when a concrete profile omits the
 * {@code signing} mapping. {@link #DISABLED} is the only explicit unsigned mode.
 * A signing-capable application service consumes this policy; merely compiling it
 * does not claim that signing is implemented.</p>
 */
public enum RepositorySigningPolicy {
    SERVER("server"),
    DISABLED("disabled");

    private final String mode;

    RepositorySigningPolicy(String mode) {
        this.mode = mode;
    }

    public String mode() {
        return mode;
    }
}
