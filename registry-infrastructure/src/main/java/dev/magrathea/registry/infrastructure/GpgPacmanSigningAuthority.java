package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.repositoryapplication.PacmanDetachedSignature;
import dev.magrathea.registry.repositoryapplication.PacmanSigningAuthority;
import dev.magrathea.registry.repositoryapplication.PacmanSigningUnavailableException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * GnuPG-backed Pacman detached-signature authority for package and repository metadata content.
 * The keyring remains at the configured external path; neither private-key material nor
 * passphrases cross this adapter boundary.
 */
public final class GpgPacmanSigningAuthority implements PacmanSigningAuthority {

    private static final int SIGNATURE_LIMIT = 1024 * 1024;
    private static final int DIAGNOSTIC_LIMIT = 1024 * 1024;
    private static final int COPY_BUFFER_SIZE = 64 * 1024;
    private static final Duration DEFAULT_PROCESS_TIMEOUT = Duration.ofMinutes(15);

    private final String executable;
    private final Path home;
    private final String keyId;
    private final Duration processTimeout;

    public GpgPacmanSigningAuthority(String executable, Path home, String keyId) {
        this(executable, home, keyId, DEFAULT_PROCESS_TIMEOUT);
    }

    public GpgPacmanSigningAuthority(String executable, Path home, String keyId,
            Duration processTimeout) {
        if (executable == null || executable.isBlank()) {
            throw new IllegalArgumentException("GPG executable must not be blank");
        }
        this.executable = executable;
        this.home = Objects.requireNonNull(home, "home").toAbsolutePath().normalize();
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException("GPG key id must not be blank");
        }
        this.keyId = keyId;
        this.processTimeout = Objects.requireNonNull(processTimeout, "processTimeout");
        if (processTimeout.isNegative() || processTimeout.isZero()) {
            throw new IllegalArgumentException("GPG process timeout must be positive");
        }
    }

    @Override
    public Mono<PacmanDetachedSignature> signDetached(String repositoryId,
            Flux<ByteBuffer> content) {
        Objects.requireNonNull(content, "content");
        if (repositoryId == null || repositoryId.isBlank()) {
            return Mono.error(new IllegalArgumentException("repositoryId must not be blank"));
        }
        return Mono.fromCallable(this::resolveKeyGeneration)
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(generation -> signWithGpg(repositoryId, generation, content))
            .onErrorMap(UncheckedIOException.class,
                failure -> new PacmanSigningUnavailableException(repositoryId))
            .onErrorMap(IOException.class,
                failure -> new PacmanSigningUnavailableException(repositoryId));
    }

    private String resolveKeyGeneration() throws IOException {
        Process process = startProcess("--with-colons", "--fingerprint", "--list-secret-keys", keyId);
        AtomicReference<byte[]> listing = new AtomicReference<>();
        AtomicReference<IOException> readerFailure = new AtomicReference<>();
        CountDownLatch readersFinished = new CountDownLatch(2);
        Thread outputReader = Thread.ofVirtual().start(() -> {
            try {
                listing.set(readBounded(process.getInputStream(), DIAGNOSTIC_LIMIT));
            } catch (IOException failure) {
                readerFailure.compareAndSet(null, failure);
                process.destroyForcibly();
            } finally {
                readersFinished.countDown();
            }
        });
        Thread diagnosticReader = Thread.ofVirtual().start(() -> {
            try {
                drain(process.getErrorStream());
            } catch (UncheckedIOException failure) {
                readerFailure.compareAndSet(null, failure.getCause());
                process.destroyForcibly();
            } finally {
                readersFinished.countDown();
            }
        });
        try {
            process.getOutputStream().close();
            int exitCode = waitFor(process);
            if (!readersFinished.await(processTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IOException("GPG key lookup output did not close within the configured bound");
            }
            if (readerFailure.get() != null) {
                throw readerFailure.get();
            }
            if (exitCode != 0) {
                throw new IOException("GPG could not resolve the configured signing key");
            }
            String keyListing = new String(Objects.requireNonNull(listing.get(),
                "GPG key listing output"), StandardCharsets.UTF_8);
            return Arrays.stream(keyListing.split("\\R"))
                .filter(line -> line.startsWith("fpr:"))
                .map(line -> line.split(":", -1))
                .filter(fields -> fields.length > 9 && !fields[9].isBlank())
                .map(fields -> fields[9])
                .findFirst()
                .orElseThrow(() -> new IOException("GPG did not expose a signing-key fingerprint"));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("GPG key lookup was interrupted", interrupted);
        } finally {
            closeProcess(process);
            outputReader.interrupt();
            diagnosticReader.interrupt();
        }
    }

    private Mono<PacmanDetachedSignature> signWithGpg(String repositoryId, String generation,
            Flux<ByteBuffer> packageContent) {
        return Mono.defer(() -> {
            Process process;
            try {
                process = startProcess("--local-user", keyId, "--detach-sign", "--output", "-");
            } catch (IOException failure) {
                return Mono.<PacmanDetachedSignature>error(
                    new PacmanSigningUnavailableException(repositoryId));
            }

            Mono<byte[]> signature = Mono.fromCallable(() -> readBounded(process.getInputStream(),
                    SIGNATURE_LIMIT))
                .subscribeOn(Schedulers.boundedElastic());
            Mono<Void> diagnostics = Mono.<Void>fromRunnable(() -> drain(process.getErrorStream()))
                .subscribeOn(Schedulers.boundedElastic());
            Mono<Void> transfer = Flux.from(packageContent)
                .concatMap(buffer -> Mono.<Void>fromRunnable(() -> write(process.getOutputStream(), buffer))
                    .subscribeOn(Schedulers.boundedElastic()))
                .then();
            Mono<Integer> exitCode = transfer
                .then(Mono.<Void>fromRunnable(() -> closeInput(process.getOutputStream()))
                    .subscribeOn(Schedulers.boundedElastic()))
                .then(Mono.fromCallable(() -> waitFor(process))
                    .subscribeOn(Schedulers.boundedElastic()));

            return Mono.zip(exitCode, signature, diagnostics.thenReturn(Boolean.TRUE))
                .timeout(processTimeout)
                .flatMap(result -> {
                    byte[] bytes = result.getT2();
                    if (result.getT1() != 0 || bytes.length == 0) {
                        return Mono.<PacmanDetachedSignature>error(
                            new PacmanSigningUnavailableException(repositoryId));
                    }
                    return Mono.just(new PacmanDetachedSignature(keyId, generation, bytes));
                })
                .onErrorMap(failure -> !(failure instanceof PacmanSigningUnavailableException),
                    failure -> new PacmanSigningUnavailableException(repositoryId))
                .doFinally(ignored -> closeProcess(process));
        });
    }

    private Process startProcess(String... arguments) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command(arguments));
        builder.environment().put("LC_ALL", "C");
        return builder.start();
    }

    private java.util.List<String> command(String... arguments) {
        java.util.ArrayList<String> command = new java.util.ArrayList<>();
        command.add(executable);
        command.add("--batch");
        command.add("--no-tty");
        command.add("--homedir");
        command.add(home.toString());
        command.addAll(java.util.List.of(arguments));
        return command;
    }

    private static void write(OutputStream output, ByteBuffer content) {
        ByteBuffer source = content.asReadOnlyBuffer();
        byte[] buffer = new byte[Math.min(COPY_BUFFER_SIZE, Math.max(1, source.remaining()))];
        try {
            while (source.hasRemaining()) {
                int length = Math.min(source.remaining(), buffer.length);
                source.get(buffer, 0, length);
                output.write(buffer, 0, length);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void closeInput(OutputStream output) {
        try {
            output.close();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        try (input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[COPY_BUFFER_SIZE];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) >= 0) {
                total += count;
                if (total > limit) {
                    throw new IOException("GPG output exceeded its configured bound");
                }
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static void drain(InputStream input) {
        try (input) {
            input.transferTo(OutputStream.nullOutputStream());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void closeProcess(Process process) {
        if (process.isAlive()) {
            process.destroyForcibly();
        }
        closeQuietly(process.getOutputStream());
        closeQuietly(process.getInputStream());
        closeQuietly(process.getErrorStream());
    }

    private static void closeQuietly(OutputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // Teardown is best-effort; the caller receives only the typed signing outcome.
        }
    }

    private static void closeQuietly(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // Teardown is best-effort; the caller receives only the typed signing outcome.
        }
    }

    private int waitFor(Process process) throws IOException {
        try {
            if (!process.waitFor(processTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new IOException("GPG signing process timed out");
            }
            return process.exitValue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("GPG signing process was interrupted", interrupted);
        }
    }
}
