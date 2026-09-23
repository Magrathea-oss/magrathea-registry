package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.DigestCalculator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.ByteBuffer;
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

    private Digest computeBlocking(byte[] bytes) {
        MessageDigest md = newDigest();
        return new Digest(hex(md.digest(bytes)));
    }

    /**
     * Updates one {@code MessageDigest} provider chunk by chunk over the streamed
     * content and reports the digest when the stream ends. The provider is the same
     * maintained "SHA-256" instance the buffered and the streamed write paths use, so
     * a streamed read cannot drift from a buffered one on identical bytes.
     */
    @Override
    public Mono<Digest> computeStreamed(Flux<ByteBuffer> content) {
        return Mono.fromCallable(Sha256Digest::newDigest)
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(md -> Flux.from(content)
                .doOnNext(chunk -> update(md, chunk))
                .then(Mono.fromSupplier(() -> new Digest(hex(md.digest())))));
    }

    private void update(MessageDigest md, ByteBuffer chunk) {
        byte[] bytes = new byte[chunk.remaining()];
        chunk.get(bytes);
        md.update(bytes);
    }

    /**
     * The maintained JDK provider the Registry digest is computed with. The
     * streaming write path of {@link FilesystemBlobStore} updates this same
     * provider chunk by chunk, so a streamed publication and a buffered one
     * compute the identical content address from the identical bytes.
     */
    public static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    /** The canonical lowercase-hex form of a raw hash, as the Digest value expects. */
    public static String hex(byte[] hash) {
        return HexFormat.of().formatHex(hash);
    }

    /** The Registry digest of a raw hash, in canonical hex form. */
    public static Digest digestOf(byte[] hash) {
        return new Digest(hex(hash));
    }
}
