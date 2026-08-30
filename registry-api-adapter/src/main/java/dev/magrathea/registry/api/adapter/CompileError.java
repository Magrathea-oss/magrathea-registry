package dev.magrathea.registry.api.adapter;

/**
 * Error JSON response body for {@code POST /profiles/compile}.
 *
 * <p>Carries a stable error code and a human-readable message, e.g. an
 * inheritance cycle or an invalid request.</p>
 */
public record CompileError(String error, String message) { }
