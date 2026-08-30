package dev.magrathea.registry.application;

/**
 * Typed error raised when a profile set contains an inheritance cycle.
 *
 * <p>Profile inheritance must be acyclic; a cycle is rejected at compilation and no
 * Repository is instantiated from any profile in the cycle (REQ-PRO-001 scenario 3).</p>
 */
public final class ProfileInheritanceCycleException extends RuntimeException {

    public ProfileInheritanceCycleException(String message) {
        super(message);
    }
}
