package dev.magrathea.registry.application;

/**
 * Typed rejection when a client-supplied blob digest does not match the
 * Registry-computed digest of the uploaded content (Registry V2).
 *
 * <p>The Registry computes the Digest from the content and never trusts a
 * client-supplied one; a mismatch is a client error, surfaced as a typed
 * application exception and mapped to a {@code 400} by the adapter.</p>
 */
public final class RegistryV2DigestMismatchException extends RuntimeException {

    private final String expected;
    private final String actual;

    public RegistryV2DigestMismatchException(String expected, String actual) {
        super("client-supplied digest " + actual + " does not match Registry-computed digest " + expected);
        this.expected = expected;
        this.actual = actual;
    }

    public String expected() {
        return expected;
    }

    public String actual() {
        return actual;
    }
}
