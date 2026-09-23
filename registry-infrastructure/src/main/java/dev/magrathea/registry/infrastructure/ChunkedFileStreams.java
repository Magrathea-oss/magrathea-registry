package dev.magrathea.registry.infrastructure;

import reactor.core.publisher.Flux;
import reactor.core.publisher.SynchronousSink;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Streams a span of a local file as bounded byte buffers (REQ-PAC-001, REQ-MVN-001,
 * REQ-OCI-001).
 *
 * <p>The Blob store and the Upload Session staging both answer a read request by handing
 * a stored file over as a cold stream of chunks instead of materializing it, and both
 * must stop at the requested length, complete at the end of the span, close the channel
 * on teardown and keep the blocking file call on an elastic thread. This helper holds
 * that shared mechanics; it names no content address, no session and no protocol, so it
 * carries no repository rule and no policy about which resource may be read.</p>
 *
 * <p>Package-private: only the infrastructure adapters that read a stored file use it.</p>
 */
final class ChunkedFileStreams {

    /** The size of one served chunk: large enough to amortize the read, small enough to stay bounded. */
    static final int CHUNK_SIZE = 64 * 1024;

    private ChunkedFileStreams() {
    }

    /**
     * Streams {@code length} bytes starting at {@code offset} of {@code file}.
     *
     * <p>An absent file completes empty. A span that reaches beyond the file signals
     * {@link IllegalArgumentException}, so a caller cannot stream a range the file does
     * not hold.</p>
     */
    static Flux<ByteBuffer> stream(Path file, long offset, long length) {
        return Flux.<ByteBuffer, State>generate(
                () -> openBlocking(file, offset, length),
                (State state, SynchronousSink<ByteBuffer> sink) -> {
                    if (state == null || state.remaining() <= 0L) {
                        sink.complete();
                        return state;
                    }
                    ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(CHUNK_SIZE, state.remaining()));
                    int read;
                    try {
                        read = state.channel().read(buffer);
                    } catch (IOException failure) {
                        sink.error(failure);
                        return state;
                    }
                    if (read <= 0) {
                        sink.complete();
                        return state;
                    }
                    buffer.flip();
                    sink.next(buffer);
                    return new State(state.channel(), state.remaining() - read);
                },
                state -> closeBlocking(state))
            .subscribeOn(Schedulers.boundedElastic());
    }

    /** Streams the whole file. */
    static Flux<ByteBuffer> stream(Path file) {
        return Flux.defer(() -> {
            if (!Files.isRegularFile(file)) {
                return Flux.empty();
            }
            try {
                return stream(file, 0L, Files.size(file));
            } catch (IOException failure) {
                return Flux.error(new java.io.UncheckedIOException(failure));
            }
        });
    }

    private static State openBlocking(Path file, long offset, long length) throws IOException {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        long stored = Files.size(file);
        if (offset < 0L || length < 0L || offset + length > stored) {
            throw new IllegalArgumentException("byte range [" + offset + ", " + (offset + length)
                + ") is outside the stored content of " + stored);
        }
        if (length == 0L) {
            return null;
        }
        FileChannel channel = FileChannel.open(file, StandardOpenOption.READ);
        channel.position(offset);
        return new State(channel, length);
    }

    private static void closeBlocking(State state) {
        if (state == null || state.channel() == null) {
            return;
        }
        try {
            state.channel().close();
        } catch (IOException ignored) {
            // Closing on teardown is best-effort; the stored file is not owned by this stream.
        }
    }

    private record State(FileChannel channel, long remaining) { }
}
