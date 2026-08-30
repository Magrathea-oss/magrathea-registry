package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Infrastructure adapter that computes the Registry digest via the maintained
 * {@code MessageDigest} "SHA-256" provider (REQ-MVN-001).
 *
 * <p>Thin adapter following {@code extract -> delegate -> response}: the digest
 * computation is delegated to the JDK {@code MessageDigest} provider and the
 * adapter only maps the raw hash bytes onto the canonical registry-domain
 * {@code Digest} value. No hand-written digest logic exists in the domain. The
 * JDK {@code MessageDigest} exposes a blocking API, so the call is isolated
 * lazily on a dedicated scheduler and never bridged back with a blocking wait.</p>
 */
public final class Sha256Digest implements DigestCalculator {

    @Override
    public Mono<Digest> compute(byte[] bytes) {
        return Mono.fromCallable(() -> computeBlocking(bytes))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private Digest computeBlocking(byte[] bytes) throws NoSuchAlgorithmException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(bytes);
        String hex = HexFormat.of().formatHex(hash);
        return new Digest(hex);
    }
}
