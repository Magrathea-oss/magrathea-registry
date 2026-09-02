package dev.magrathea.registry.api.adapter;

/**
 * Error JSON body for hosted-artifact HTTP endpoints (REQ-MVN-001).
 *
 * <p>Carries a stable error code and a human-readable message, e.g. an
 * immutable-write rejection on {@code PUT}.</p>
 */
public record StoreError(String error, String message) { }
