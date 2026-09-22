package dev.magrathea.registry.application;

/**
 * Rejected publication whose content exceeds the declared upload capacity
 * (REQ-PAC-001).
 *
 * <p>The Registry publishes hosted artifacts from a streamed request body, so the
 * amount of content a publication may carry is bounded by an explicitly configured
 * capacity rather than by the memory the request path happens to hold. The
 * exception carries the offending size and the configured limit so the adapter can
 * render a typed error without inferring either value.</p>
 *
 * <p>This is a use-case rejection, not a transport failure: no Blob is published,
 * no Reference is created, and the staged content is discarded.</p>
 */
public final class ArtifactTooLargeException extends RuntimeException {

    public ArtifactTooLargeException(long content, long maxUploadSize) {
        super("published content of " + content + " bytes exceeds the declared upload capacity of "
            + maxUploadSize + " bytes");
    }
}
